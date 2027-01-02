package com.melodify.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Lightweight track loudness leveller. It measures short PCM windows, slowly
 * adjusts gain toward a -18 dBFS RMS target, and applies a peak ceiling.
 * This is playback levelling, not EBU R128/ITU loudness mastering.
 */
class TrackLoudnessProcessor : BaseAudioProcessor() {
    @Volatile var enabled: Boolean = false
    private var smoothedGain = 1.0

    /** Start the next track without carrying the previous track's gain envelope. */
    fun resetForTrack() {
        smoothedGain = 1.0
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush() {
        smoothedGain = 1.0
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val size = inputBuffer.remaining()
        val output = replaceOutputBuffer(size).order(ByteOrder.LITTLE_ENDIAN)
        val source = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val encoding = inputAudioFormat.encoding
        if (!enabled || (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT)) {
            output.put(source)
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val sampleBytes = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val sampleCount = size / sampleBytes
        if (sampleCount == 0) {
            output.put(source)
            inputBuffer.position(inputBuffer.limit())
            return
        }

        var energy = 0.0
        var peak = 0.0
        val scan = source.duplicate()
        repeat(sampleCount) {
            val value = if (encoding == C.ENCODING_PCM_FLOAT) scan.float.toDouble()
                else scan.short.toDouble() / 32768.0
            val magnitude = kotlin.math.abs(value)
            energy += value * value
            if (magnitude > peak) peak = magnitude
        }
        val rms = sqrt(energy / sampleCount)
        val desiredGain = if (rms > 0.0005) (0.126 / rms).coerceIn(0.5, 2.0) else 1.0
        val smoothing = if (desiredGain < smoothedGain) 0.22 else 0.06
        smoothedGain += (desiredGain - smoothedGain) * smoothing
        val peakLimitedGain = if (peak > 0.0001) minOf(smoothedGain, 0.98 / peak) else smoothedGain

        repeat(sampleCount) {
            val sample = if (encoding == C.ENCODING_PCM_FLOAT) source.float.toDouble()
                else source.short.toDouble() / 32768.0
            val adjusted = (sample * peakLimitedGain).coerceIn(-0.98, 0.98)
            if (encoding == C.ENCODING_PCM_FLOAT) output.putFloat(adjusted.toFloat())
            else output.putShort((adjusted * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
        }
        inputBuffer.position(inputBuffer.limit())
    }
}

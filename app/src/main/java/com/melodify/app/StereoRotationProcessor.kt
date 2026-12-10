package com.melodify.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Gentle stereo autopan for decoded stereo PCM. Mono and non-stereo layouts pass through.
 * Speed is expressed in cycles per minute (5..40); depth is 0..100 percent.
 */
class StereoRotationProcessor : BaseAudioProcessor() {
    @Volatile var enabled: Boolean = false
    @Volatile var speed: Int = 15
    @Volatile var depth: Int = 85
    private var phase = 0.0
    private var sampleRate = 44100

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        return if (inputAudioFormat.channelCount == 2 &&
            (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT)
        ) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun onFlush() {
        phase = 0.0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        val output = replaceOutputBuffer(size).order(ByteOrder.LITTLE_ENDIAN)
        val source = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val format = inputAudioFormat
        if (!enabled || format.channelCount != 2 ||
            (format.encoding != C.ENCODING_PCM_16BIT && format.encoding != C.ENCODING_PCM_FLOAT)
        ) {
            output.put(source)
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val floatPcm = format.encoding == C.ENCODING_PCM_FLOAT
        val frameBytes = if (floatPcm) 8 else 4
        val frames = size / frameBytes
        val cycleHz = speed.coerceIn(5, 40) / 60.0
        val depthAmount = depth.coerceIn(0, 100) / 100.0
        repeat(frames) {
            val left = if (floatPcm) source.float.toDouble() else source.short.toDouble() / 32768.0
            val right = if (floatPcm) source.float.toDouble() else source.short.toDouble() / 32768.0
            val pan = sin(phase) * depthAmount
            val angle = (pan + 1.0) * PI / 4.0
            // Balance the stereo image by attenuating the opposite channel only.
            // Never add gain above unity, so the 8D motion does not create clipping.
            val leftGain = if (pan > 0.0) cos(angle) * kotlin.math.sqrt(2.0) else 1.0
            val rightGain = if (pan < 0.0) sin(angle) * kotlin.math.sqrt(2.0) else 1.0
            val outLeft = (left * leftGain).coerceIn(-1.0, 1.0)
            val outRight = (right * rightGain).coerceIn(-1.0, 1.0)
            if (floatPcm) {
                output.putFloat(outLeft.toFloat())
                output.putFloat(outRight.toFloat())
            } else {
                output.putShort((outLeft * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
                output.putShort((outRight * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
            }
            phase += 2.0 * PI * cycleHz / sampleRate
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
        }
        inputBuffer.position(inputBuffer.limit())
    }
}

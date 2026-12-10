package com.melodify.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Original stereo headphone crossfeed and mid/side stage processor.
 * Crossfeed uses a smoothed opposite-channel signal; stage width adjusts the side component.
 * Unsupported layouts/encodings pass through unchanged.
 */
class StereoEnhancementProcessor : BaseAudioProcessor() {
    @Volatile var crossfeedEnabled: Boolean = false
    @Volatile var crossfeedAmount: Int = 35
    @Volatile var stageEnabled: Boolean = false
    @Volatile var stageWidth: Int = 120

    private var lowLeft = 0.0
    private var lowRight = 0.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.channelCount == 2 &&
            (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT)
        ) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun onFlush() {
        lowLeft = 0.0
        lowRight = 0.0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        val output = replaceOutputBuffer(size).order(ByteOrder.LITTLE_ENDIAN)
        val source = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val format = inputAudioFormat
        if (format.channelCount != 2 ||
            (format.encoding != C.ENCODING_PCM_16BIT && format.encoding != C.ENCODING_PCM_FLOAT) ||
            (!crossfeedEnabled && !stageEnabled)
        ) {
            output.put(source)
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val floatPcm = format.encoding == C.ENCODING_PCM_FLOAT
        val frameBytes = if (floatPcm) 8 else 4
        val frames = size / frameBytes
        val crossMix = if (crossfeedEnabled) crossfeedAmount.coerceIn(0, 100) / 100.0 * 0.22 else 0.0
        val width = if (stageEnabled) stageWidth.coerceIn(100, 160) / 100.0 else 1.0
        val smoothing = 0.075

        repeat(frames) {
            val left = if (floatPcm) source.float.toDouble() else source.short.toDouble() / 32768.0
            val right = if (floatPcm) source.float.toDouble() else source.short.toDouble() / 32768.0

            // A gentle one-pole low-pass prevents the crossfeed from collapsing stereo highs.
            lowLeft += smoothing * (left - lowLeft)
            lowRight += smoothing * (right - lowRight)
            val fedLeft = left + lowRight * crossMix
            val fedRight = right + lowLeft * crossMix

            val mid = (fedLeft + fedRight) * 0.5
            val side = (fedLeft - fedRight) * 0.5 * width
            val outLeft = (mid + side).coerceIn(-1.0, 1.0)
            val outRight = (mid - side).coerceIn(-1.0, 1.0)

            if (floatPcm) {
                output.putFloat(outLeft.toFloat())
                output.putFloat(outRight.toFloat())
            } else {
                output.putShort((outLeft * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
                output.putShort((outRight * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
            }
        }
        inputBuffer.position(inputBuffer.limit())
    }
}

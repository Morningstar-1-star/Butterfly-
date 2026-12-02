package com.example.subtitle

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 / ExoPlayer non-blocking Live Audio Tap (`BaseAudioProcessor`).
 *
 * Attached to ExoPlayer's `DefaultAudioSink` in `PlayerCore`.
 * Passes the original audio buffer straight through to the speaker with zero latency,
 * while tapping a lightweight copy, downmixing multi-channel audio to mono, resampling
 * to 16,000 Hz normalized float PCM (-1.0f..+1.0f), and handing 0.5-second chunks (8,000 samples)
 * to [LiveSubtitleEngine] when live AI subtitles are active.
 */
class LiveAudioTapProcessor : BaseAudioProcessor() {

    companion object {
        private const val TARGET_SAMPLE_RATE = 16000
        // Deliver audio chunks every ~0.35 seconds (5,600 samples at 16 kHz) for low latency
        private const val CHUNK_SAMPLES_16K = 5600
    }

    private var monoScratch = FloatArray(8192)
    private var resampleAccumulator = FloatArray(CHUNK_SAMPLES_16K * 2)
    private var accumulatedCount = 0
    private var fractionalPos = 0.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        ) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        // Only tap and resample when LiveSubtitleEngine is enabled
        if (LiveSubtitleEngine.isEnabled.value) {
            val slice = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)
            tapAndResampleTo16kMono(slice, remaining)
        }

        // Always pass original audio unmodified to the output buffer so playback never stalls
        val outBuffer = replaceOutputBuffer(remaining)
        outBuffer.put(inputBuffer)
        outBuffer.flip()
    }

    private fun tapAndResampleTo16kMono(buffer: ByteBuffer, byteCount: Int) {
        val inFormat = inputAudioFormat
        val inSampleRate = inFormat.sampleRate
        val inChannels = inFormat.channelCount.coerceAtLeast(1)
        val encoding = inFormat.encoding

        if (inSampleRate <= 0) return

        val is16Bit = encoding == C.ENCODING_PCM_16BIT
        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        if (!is16Bit && !isFloat) return

        val bytesPerSample = if (is16Bit) 2 else 4
        val totalSamples = byteCount / bytesPerSample
        val frameCount = totalSamples / inChannels
        if (frameCount <= 0) return

        if (monoScratch.size < frameCount) {
            monoScratch = FloatArray(frameCount * 2)
        }

        // 1. Downmix N-channel PCM to normalized mono FloatArray (-1.0f .. 1.0f)
        val invChannels = 1.0f / inChannels.toFloat()
        if (is16Bit) {
            for (f in 0 until frameCount) {
                var sum = 0f
                for (ch in 0 until inChannels) {
                    sum += buffer.short / 32768.0f
                }
                monoScratch[f] = (sum * invChannels).coerceIn(-1.0f, 1.0f)
            }
        } else {
            for (f in 0 until frameCount) {
                var sum = 0f
                for (ch in 0 until inChannels) {
                    val sample = buffer.float
                    if (!sample.isNaN() && !sample.isInfinite()) {
                        sum += sample
                    }
                }
                monoScratch[f] = (sum * invChannels).coerceIn(-1.0f, 1.0f)
            }
        }

        // 2. Linearly resample from inSampleRate (e.g., 44.1 kHz / 48 kHz) to 16,000 Hz
        if (inSampleRate == TARGET_SAMPLE_RATE) {
            appendResampledSamples(monoScratch, frameCount)
            return
        }

        val step = inSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        var pos = fractionalPos
        while (pos < frameCount) {
            val idx = pos.toInt()
            val frac = (pos - idx).toFloat()
            val s0 = monoScratch[idx]
            val s1 = if (idx + 1 < frameCount) monoScratch[idx + 1] else s0
            val interpolated = s0 + frac * (s1 - s0)

            if (accumulatedCount >= resampleAccumulator.size) {
                flushAccumulator()
            }
            resampleAccumulator[accumulatedCount++] = interpolated
            if (accumulatedCount >= CHUNK_SAMPLES_16K) {
                flushAccumulator()
            }
            pos += step
        }
        fractionalPos = (pos - frameCount).coerceAtLeast(0.0)
    }

    private fun appendResampledSamples(samples: FloatArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val space = CHUNK_SAMPLES_16K - accumulatedCount
            val toCopy = minOf(space, count - offset)
            System.arraycopy(samples, offset, resampleAccumulator, accumulatedCount, toCopy)
            accumulatedCount += toCopy
            offset += toCopy
            if (accumulatedCount >= CHUNK_SAMPLES_16K) {
                flushAccumulator()
            }
        }
    }

    private fun flushAccumulator() {
        if (accumulatedCount <= 0) return
        val chunk = resampleAccumulator.copyOfRange(0, accumulatedCount)
        accumulatedCount = 0
        LiveSubtitleEngine.feedPcm16kMono(chunk)
    }

    override fun onFlush() {
        accumulatedCount = 0
        fractionalPos = 0.0
    }

    override fun onReset() {
        accumulatedCount = 0
        fractionalPos = 0.0
    }
}

object LiveAudioTap {
    val processorInstance: LiveAudioTapProcessor by lazy { LiveAudioTapProcessor() }
}

package org.feoearth.coda

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private val spectrum = MutableSharedFlow<List<Float>>(extraBufferCapacity = 1)
internal val playbackSpectrum = spectrum.asSharedFlow()
internal const val PLAYBACK_BANDS = 6

@OptIn(UnstableApi::class)
internal class PlaybackSpectrum : TeeAudioProcessor.AudioBufferSink {
    private val size = 2048
    private val analysis = SpectrumAnalyzer(size)
    private val samples = FloatArray(size)
    private var samplesRead = 0
    private var skipFrames = 0
    private var channels = 0
    private var rate = 0

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        channels = if (encoding == C.ENCODING_PCM_16BIT) channelCount else 0
        rate = sampleRateHz
        samplesRead = 0
        skipFrames = 0
        spectrum.tryEmit(List(PLAYBACK_BANDS) { 0f })
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (channels <= 0 || rate <= 0 || spectrum.subscriptionCount.value == 0) {
            samplesRead = 0
            skipFrames = 0
            return
        }
        val pcm = buffer.duplicate().order(ByteOrder.nativeOrder())
        val frameBytes = channels * Short.SIZE_BYTES
        while (pcm.remaining() >= frameBytes) {
            if (skipFrames > 0) {
                val frames = minOf(skipFrames, pcm.remaining() / frameBytes)
                pcm.position(pcm.position() + frames * frameBytes)
                skipFrames -= frames
                continue
            }
            var sum = 0
            repeat(channels) { sum += pcm.short }
            samples[samplesRead++] = sum / (32768f * channels)
            if (samplesRead == size) {
                spectrum.tryEmit(analysis.bands(samples, rate))
                samplesRead = 0
                skipFrames = (rate / 18 - size).coerceAtLeast(0)
            }
        }
    }
}

internal class SpectrumAnalyzer(private val size: Int) {
    private val real = FloatArray(size)
    private val imaginary = FloatArray(size)
    private val window = FloatArray(size) { .5f - .5f * cos(2 * PI * it / (size - 1)).toFloat() }
    private val cosine = FloatArray(size / 2) { cos(-2 * PI * it / size).toFloat() }
    private val sine = FloatArray(size / 2) { sin(-2 * PI * it / size).toFloat() }
    private val bitCount = Integer.numberOfTrailingZeros(size)
    private val edges = intArrayOf(20, 75, 170, 400, 1600, 4800, 14000)

    fun bands(samples: FloatArray, rate: Int): List<Float> {
        for (index in 0 until size) {
            val reversed = Integer.reverse(index) ushr (Int.SIZE_BITS - bitCount)
            real[reversed] = samples[index] * window[index]
            imaginary[reversed] = 0f
        }
        var width = 2
        while (width <= size) {
            val half = width / 2
            for (start in 0 until size step width) {
                for (offset in 0 until half) {
                    val left = start + offset
                    val right = left + half
                    val phase = offset * size / width
                    val re = real[right] * cosine[phase] - imaginary[right] * sine[phase]
                    val im = real[right] * sine[phase] + imaginary[right] * cosine[phase]
                    real[right] = real[left] - re
                    imaginary[right] = imaginary[left] - im
                    real[left] += re
                    imaginary[left] += im
                }
            }
            width *= 2
        }
        val peaks = FloatArray(PLAYBACK_BANDS)
        var band = 0
        for (bin in 1 until size / 2) {
            val frequency = bin * rate.toLong() / size
            if (frequency < edges.first()) continue
            while (frequency >= edges[band + 1]) {
                if (++band == peaks.size) break
            }
            if (band == peaks.size) break
            peaks[band] = maxOf(peaks[band], real[bin] * real[bin] + imaginary[bin] * imaginary[bin])
        }
        return peaks.map { (sqrt(sqrt(it) * 4f / size) * 1.7f).coerceIn(0f, 1f) }
    }
}

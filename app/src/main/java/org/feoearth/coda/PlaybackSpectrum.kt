package org.feoearth.coda

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln1p
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

internal const val PLAYBACK_BANDS = 6
private const val FftSize = 1024
private const val Hop = FftSize / 2
private const val SpectrumLifetime = 150_000_000L

internal data class SpectrumFrame(val bands: FloatArray, val received: Long, val generation: Int)
internal data class SpectrumPeaks(val bass: Float, val melody: Float, val received: Long, val generation: Int)

internal object PlaybackSpectrumSource {
    val readers = AtomicInteger()
    val generation = AtomicInteger()
    @Volatile private var trackId: String? = null

    fun selectTrack(id: String?) {
        trackId = id
        invalidate()
    }

    private val latest = AtomicReference<SpectrumFrame>()
    private val peaks = AtomicReference<SpectrumPeaks>()

    fun invalidate() { generation.incrementAndGet() }

    fun publish(frame: SpectrumFrame, bass: Float, melody: Float) {
        if (frame.generation != generation.get()) return
        latest.set(frame)
        if (bass > 0f || melody > 0f) {
            peaks.updateAndGet { old ->
                val valid = old != null && old.generation == frame.generation &&
                    frame.received - old.received <= SpectrumLifetime
                SpectrumPeaks(maxOf(bass, if (valid) old!!.bass else 0f),
                    maxOf(melody, if (valid) old!!.melody else 0f), frame.received, frame.generation)
            }
        }
    }

    fun levels(now: Long, id: String?): FloatArray? = latest.get()?.takeIf {
        id != null && id == trackId &&
        it.generation == generation.get() && now - it.received <= SpectrumLifetime
    }?.bands

    fun takePeaks(now: Long, id: String?): SpectrumPeaks? = peaks.getAndSet(null)?.takeIf {
        id != null && id == trackId &&
        it.generation == generation.get() && now - it.received <= SpectrumLifetime
    }
}

/** Copies bounded PCM hops. FFT, normalization and publication run on a lower-priority worker. */
@OptIn(UnstableApi::class)
internal class PlaybackSpectrum : AutoCloseable {
    private class Block {
        val pcm = FloatArray(Hop)
        var generation = 0
        var number = 0L
        var rate = 0
        var received = 0L
    }

    private val input = Array(8) { Block() }
    private val read = AtomicInteger()
    private val written = AtomicInteger()
    private var fill = 0
    private var epoch = -1
    private var number = 0L
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var rate = 0
    private var frameBytes = 0
    @Volatile private var closed = false
    private val worker = Thread(::consume, "Coda spectrum").apply {
        isDaemon = true
        priority = Thread.NORM_PRIORITY - 1
        start()
    }

    fun configure(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        PlaybackSpectrumSource.invalidate()
        rate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        frameBytes = channelCount * pcmBytes(encoding)
        fill = 0
    }

    fun accept(buffer: ByteBuffer, start: Int, end: Int) {
        if (closed || frameBytes <= 0 || rate <= 0 || PlaybackSpectrumSource.readers.get() == 0) {
            fill = 0
            return
        }
        val generation = PlaybackSpectrumSource.generation.get()
        if (epoch != generation) {
            fill = 0
            epoch = generation
        }
        val pcm = buffer.duplicate().order(ByteOrder.nativeOrder())
        pcm.limit(end).position(start)
        while (pcm.remaining() >= frameBytes) {
            val write = written.get()
            val block = input[write and (input.size - 1)]
            if (write - read.get() >= input.size) {
                number++
                return
            }
            var sum = 0f
            repeat(channels) { sum += readPcm(pcm, encoding) }
            block.pcm[fill++] = sum / channels
            if (fill == Hop) {
                fill = 0
                block.number = number++
                block.generation = generation
                block.rate = rate
                block.received = System.nanoTime()
                written.lazySet(write + 1)
                LockSupport.unpark(worker)
            }
        }
    }

    private fun consume() {
        val analyzer = SpectrumAnalyzer(FftSize)
        val window = FloatArray(FftSize)
        var epoch = -1
        var number = -2L
        var filled = false
        while (!closed) {
            val index = read.get()
            if (index == written.get()) {
                LockSupport.park()
                continue
            }
            val block = input[index and (input.size - 1)]
            if (epoch != block.generation || block.number != number + 1) {
                epoch = block.generation
                analyzer.reset(block.rate)
                filled = false
            }
            number = block.number
            block.pcm.copyInto(window, if (filled) Hop else 0)
            if (filled && epoch == PlaybackSpectrumSource.generation.get() &&
                System.nanoTime() - block.received <= SpectrumLifetime) {
                val bands = analyzer.analyze(window, Hop)
                PlaybackSpectrumSource.publish(SpectrumFrame(bands, block.received, epoch), analyzer.bass, analyzer.melody)
            }
            if (filled) window.copyInto(window, 0, Hop, FftSize)
            filled = true
            read.lazySet(index + 1)
        }
    }

    override fun close() {
        closed = true
        PlaybackSpectrumSource.invalidate()
        LockSupport.unpark(worker)
    }
}

/** Observe only newly consumed bytes, including the float path that bypasses PCM processors. */
@OptIn(UnstableApi::class)
internal class SpectrumAudioSink(delegate: AudioSink, private val spectrum: PlaybackSpectrum) : ForwardingAudioSink(delegate) {
    private var rate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
        rate = inputFormat.sampleRate
        channels = inputFormat.channelCount
        encoding = if (inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW) inputFormat.pcmEncoding else C.ENCODING_INVALID
        spectrum.configure(rate, channels, encoding)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val start = buffer.position()
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val end = buffer.position()
        if (end > start && encoding != C.ENCODING_INVALID) spectrum.accept(buffer, start, end)
        return handled
    }

    override fun flush() {
        super.flush()
        spectrum.configure(rate, channels, encoding)
    }

    override fun reset() {
        super.reset()
        spectrum.configure(0, 0, C.ENCODING_INVALID)
        encoding = C.ENCODING_INVALID
    }
}

@OptIn(UnstableApi::class)
private fun pcmBytes(encoding: Int): Int = when (encoding) {
    C.ENCODING_PCM_8BIT -> 1
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
    C.ENCODING_PCM_24BIT -> 3
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
    else -> 0
}

@OptIn(UnstableApi::class)
internal fun readPcm(pcm: ByteBuffer, encoding: Int): Float = when (encoding) {
    C.ENCODING_PCM_8BIT -> ((pcm.get().toInt() and 255) - 128) / 128f
    C.ENCODING_PCM_16BIT -> pcm.short / 32768f
    C.ENCODING_PCM_16BIT_BIG_ENDIAN -> java.lang.Short.reverseBytes(pcm.short) / 32768f
    C.ENCODING_PCM_24BIT -> {
        val lo = pcm.get().toInt() and 255
        val mid = pcm.get().toInt() and 255
        ((pcm.get().toInt() shl 16) or (mid shl 8) or lo) / 8388608f
    }
    C.ENCODING_PCM_32BIT -> pcm.int / 2147483648f
    C.ENCODING_PCM_FLOAT -> pcm.float.let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
    else -> 0f
}

internal class SpectrumOnsetDetector {
    private var average = 0f
    private var deviation = 0f
    private var cooldown = 0f
    private var primed = false

    fun reset() { average = 0f; deviation = 0f; cooldown = 0f; primed = false }

    fun advance(flux: Float, audible: Boolean, dt: Float): Float {
        cooldown = (cooldown - dt).coerceAtLeast(0f)
        if (!primed) {
            primed = true
            average = flux
            return 0f
        }
        val threshold = maxOf(.012f, average + deviation * 1.5f)
        val onset = if (audible && cooldown == 0f && flux > threshold) {
            ((flux - threshold) / maxOf(.05f, threshold * 2)).coerceAtMost(1f)
        } else 0f
        val blend = fluidResponse(dt, .45f)
        deviation += (abs(flux - average) - deviation) * blend
        average += (flux - average) * blend
        if (onset > 0f) cooldown = .08f
        return onset
    }
}

internal class SpectrumAnalyzer(private val size: Int) {
    private val real = FloatArray(size)
    private val imaginary = FloatArray(size)
    private val window = FloatArray(size) { .5f - .5f * cos(2 * PI * it / size).toFloat() }
    private val cosine = FloatArray(size / 2) { cos(-2 * PI * it / size).toFloat() }
    private val sine = FloatArray(size / 2) { sin(-2 * PI * it / size).toFloat() }
    private val bitCount = Integer.numberOfTrailingZeros(size)
    private val magnitudes = FloatArray(size / 2)
    private val compressed = FloatArray(size / 2)
    private val last = FloatArray(size / 2)
    private val bands = arrayOf(
        Band(60, 250, -44, -20), Band(250, 800, -46, -26),
        Band(800, 2500, -62, -36), Band(2500, 8000, -72, -50),
        Band(40, 120, -44, -18), Band(120, 300, -44, -20), Band(300, 800, -46, -26),
        Band(800, 2000, -60, -34), Band(2000, 5000, -68, -44), Band(5000, 12000, -76, -54),
    )
    private val onset = Array(4) { SpectrumOnsetDetector() }
    private var rate = 44100
    var bass = 0f
        private set
    var melody = 0f
        private set

    private class Band(val low: Int, val high: Int, val floor: Int, val ceiling: Int) {
        var first = 0
        var end = 0
        var lower = 0f
        var upper = 0f
        var level = 0f
    }

    fun reset(sampleRate: Int) {
        rate = sampleRate.coerceAtLeast(1)
        for (band in bands) {
            val width = rate.toFloat() / size
            band.first = (band.low / width).toInt().coerceAtLeast(1)
            band.end = (band.high / width).toInt().coerceAtMost(size / 2 - 1)
            band.lower = band.floor.toFloat()
            band.upper = band.ceiling.toFloat()
            band.level = 0f
        }
        last.fill(0f)
        onset.forEach { it.reset() }
        bass = 0f
        melody = 0f
    }

    fun analyze(samples: FloatArray, hop: Int): FloatArray {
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
        for (bin in 1 until size / 2) {
            magnitudes[bin] = sqrt(real[bin] * real[bin] + imaginary[bin] * imaginary[bin]) / size
            compressed[bin] = ln1p(magnitudes[bin] * 1000f)
        }
        val dt = hop.toFloat() / rate
        val attack = fluidResponse(dt, .03f)
        val release = fluidResponse(dt, .16f)
        val rise = fluidResponse(dt, .15f)
        val fall = fluidResponse(dt, .5f)
        bass = 0f
        melody = 0f
        for ((i, band) in bands.withIndex()) {
            if (band.first > band.end) continue
            var mean = 0f
            var flux = 0f
            for (bin in band.first..band.end) {
                mean += magnitudes[bin]
                if (i < onset.size) flux += (compressed[bin] - last[bin]).coerceAtLeast(0f)
            }
            val bins = band.end - band.first + 1
            val db = 20f * log10((mean / bins).coerceAtLeast(1e-9f))
            if (i < onset.size) {
                val peak = onset[i].advance(flux / bins, db > -70f, dt)
                if (i == 0) bass = peak
                if (i == 1 || i == 2) melody = maxOf(melody, peak)
            }
            if (db > -95f) {
                band.upper += if (db > band.upper) (db - band.upper) * rise else -dt
                band.lower += if (db < band.lower) (db - band.lower) * fall else dt
                if (band.upper - band.lower > 42f) band.lower = band.upper - 42f
                if (band.upper - band.lower < 6f) {
                    val center = (band.upper + band.lower) * .5f
                    band.upper = center + 3f
                    band.lower = center - 3f
                }
            }
            val target = if (band.upper > -70f) ((db - band.lower) / (band.upper - band.lower)).coerceIn(0f, 1f) else 0f
            band.level += (target - band.level) * if (target > band.level) attack else release
        }
        compressed.copyInto(last)
        return FloatArray(PLAYBACK_BANDS) { bands[it + onset.size].level }
    }
}

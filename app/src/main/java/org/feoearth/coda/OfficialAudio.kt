// SPDX-License-Identifier: AGPL-3.0-or-later
// Stream validation and CDN selection adapted from Coda v0.1.4.
package org.feoearth.coda

import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.util.ParsableBitArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.MpegAudioUtil
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

internal data class OfficialAudio(
    val url: URI, val quality: AudioQuality?, val bytes: Long? = null, val bitrate: Int? = null,
    val fileId: String? = null, val verified: Boolean = true, val tierCode: String? = null,
    val estimatedBitrate: Boolean = false,
    val preview: Boolean = false,
    val specification: AudioSpecification? = null,
    val durationMs: Long? = null,
    val responseMs: Long? = null,
)

internal data class DetectedQuality(val quality: AudioQuality, val bitrate: Int? = null, val estimated: Boolean = false) {
    val label: String get() = bitrate?.takeIf { it > 0 }?.let {
        quality.label + (if (estimated) " · 约 " else " · ") + (it / 1000) + " kbps"
    } ?: quality.label
}

internal data class AudioSpecification(
    val mime: String,
    val sampleRate: Int = 0,
    val bitsPerSample: Int = 0,
    val channels: Int = 0,
    val bitrate: Int? = null,
    val codecs: String? = null,
) {
    val lossless: Boolean get() = mime in setOf("audio/flac", "audio/alac", "audio/raw")

    fun tier(rate: Int?): AudioQuality? = if (lossless) {
        if (sampleRate > 48_000 || bitsPerSample > 16) AudioQuality.HiRes else AudioQuality.Lossless
    } else (rate ?: bitrate)?.let(AudioHeader::lossyTier)
}

@OptIn(UnstableApi::class)
internal object AudioHeader {
    private fun bits(value: Byte) = value.toInt() and 255

    fun tier(data: ByteArray, mime: String?, rate: Int? = null): AudioQuality? {
        val specification = specification(data)
        if (specification != null) return specification.tier(rate)
        return rate?.takeIf { it > 0 && isLossy(data, mime) }?.let(::lossyTier)
    }

    fun specification(data: ByteArray): AudioSpecification? {
        if (data.size >= 42 && data.startsWithAscii("fLaC")) {
            val sampleRate = (bits(data[18]) shl 12) or (bits(data[19]) shl 4) or (bits(data[20]) ushr 4)
            val depth = (((bits(data[20]) and 1) shl 4) or (bits(data[21]) ushr 4)) + 1
            val channels = ((bits(data[20]) and 0x0e) shr 1) + 1
            return AudioSpecification("audio/flac", sampleRate, depth, channels).takeIf { sampleRate > 0 }
        }
        if (data.size >= 12 && data.startsWithAscii("RIFF") && data.startsWithAscii("WAVE", 8)) {
            fun readLE(offset: Int, bytes: Int) =
                (0 until bytes).sumOf { bits(data[offset + it]) shl (it * 8) }
            var offset = 12
            while (offset <= data.size - 8) {
                val size = readLE(offset + 4, 4)
                val fmt = data.startsWithAscii("fmt ", offset)
                val start = offset + 8
                if (size < 0 || size > data.size - start) return null
                if (fmt && size >= 16) {
                    val type = readLE(start, 2)
                    val encoding = if (type == 0xfffe && size >= 40) readLE(start + 24, 2) else type
                    val pcm = encoding == 1 || encoding == 3
                    return AudioSpecification("audio/raw", readLE(start + 4, 4), readLE(start + 14, 2), readLE(start + 2, 2))
                        .takeIf { pcm && it.sampleRate > 0 && it.channels in 1..32 }
                }
                offset = start + size + size % 2
            }
        }
        var offset = 0
        if (data.size >= 10 && data.startsWithAscii("ID3")) {
            offset = 10 + (6..9).fold(0) { size, index -> (size shl 7) or (bits(data[index]) and 127) }
            if (bits(data[5]) and 0x10 != 0) offset += 10
        }
        if (offset > data.size - 7) return null
        if (bits(data[offset]) == 0xff && bits(data[offset + 1]) and 0xf6 == 0xf0) {
            val rates = intArrayOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)
            val rate = rates.getOrNull((bits(data[offset + 2]) shr 2) and 15) ?: return null
            val channels = ((bits(data[offset + 2]) and 1) shl 2) or (bits(data[offset + 3]) shr 6)
            val channelsCount = if (channels == 7) 8 else channels
            return AudioSpecification("audio/mp4a-latm", rate, channels = channelsCount)
        }
        if (bits(data[offset]) == 0x0b && bits(data[offset + 1]) == 0x77 && data.size - offset >= 16) {
            return runCatching {
                val header = ParsableBitArray(data).apply { position = offset * 8 }
                val info = Ac3Util.parseAc3SyncframeInfo(header)
                AudioSpecification(info.mimeType ?: return null, info.sampleRate, channels = info.channelCount,
                    bitrate = info.bitrate.takeIf { it > 0 })
            }.getOrNull()
        }
        val header = (offset until offset + 4).fold(0) { value, index -> (value shl 8) or bits(data[index]) }
        return MpegAudioUtil.Header().takeIf { it.setForHeaderData(header) }?.let {
            AudioSpecification(it.mimeType ?: "audio/mpeg", it.sampleRate, channels = it.channels, bitrate = it.bitrate)
        }
    }

    fun isLossy(data: ByteArray, mime: String?): Boolean =
        data.size >= 4 && (data.copyOfRange(0, 3).contentEquals("ID3".toByteArray()) ||
            bits(data[0]) == 255 && (bits(data[1]) and 224) == 224 ||
            data.copyOfRange(0, 4).contentEquals("OggS".toByteArray())) ||
            mime?.substringBefore(';') in setOf("audio/mpeg", "audio/mp4", "audio/aac", "audio/ogg")

    fun lossyTier(bitrate: Int?): AudioQuality = when {
        bitrate != null && bitrate >= 256_000 -> AudioQuality.Extra
        bitrate != null && bitrate >= 160_000 -> AudioQuality.Higher
        else -> AudioQuality.Standard
    }
}

private fun ByteArray.startsWithAscii(text: String, offset: Int = 0): Boolean =
    offset >= 0 && size - offset >= text.length && text.indices.all { this[offset + it].toInt() == text[it].code }

internal object NeteaseCdn {
    private val hostPattern = Regex("""m(\d+)(c)?\.music\.126\.net""")
    private data class Entry(val failed: Long? = null, val answered: Long? = null)
    private val hosts = HashMap<String, Entry>()
    private const val ttl = 600_000L

    fun alternate(uri: URI): URI? {
        val host = uri.host?.lowercase() ?: return null
        val match = hostPattern.matchEntire(host) ?: return null
        val twin = "m" + match.groupValues[1] + (if (match.groupValues[2].isEmpty()) "c" else "") + ".music.126.net"
        // The path and query contain the signed address and must remain byte-for-byte identical.
        return URI(uri.toASCIIString().replaceFirst("://"+ uri.rawAuthority, "://$twin"))
    }

    @Synchronized
    fun preferred(uri: URI, now: Long = uptime()): URI {
        val twin = alternate(uri) ?: return uri
        val origin = hosts[uri.host]
        val alternate = hosts[twin.host]
        return if (fresh(origin, now) && (!fresh(alternate, now) || (alternate?.answered ?: 0) > (origin?.answered ?: 0))) twin else uri
    }

    @Synchronized
    fun failure(uri: URI, error: Throwable, now: Long = uptime()): URI? {
        if (generateSequence(error) { it.cause }.none {
            it is UnknownHostException || it is ConnectException || it is SocketTimeoutException ||
                it is SSLPeerUnverifiedException || it is SSLHandshakeException
        }) return null
        val twin = alternate(uri) ?: return null
        hosts[uri.host] = hosts[uri.host]?.copy(failed = now) ?: Entry(failed = now)
        return twin.takeUnless { fresh(hosts[twin.host], now) }
    }

    @Synchronized
    fun reachable(uri: URI, now: Long = uptime()) {
        if (alternate(uri) != null) hosts[uri.host] = Entry(answered = now)
    }

    private fun uptime() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
    private fun fresh(entry: Entry?, now: Long) = entry?.failed?.let { now - it < ttl } == true
}

internal object OfficialAudioProbe {
    internal enum class Result { Playable, Forbidden, Unknown }
    internal data class Response(
        val result: Result, val tier: AudioQuality? = null, val length: Long? = null,
        val specification: AudioSpecification? = null, val bitrate: Int? = null, val estimated: Boolean = false,
        val duration: Long? = null,
        val responseMs: Long? = null,
    )
    private val client = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).followRedirects(false)
        .followSslRedirects(false).build()
    private val pool = Executors.newFixedThreadPool(12) { task -> Thread(task, "Coda audio probe").apply { isDaemon = true } }

    private fun call(uri: URI, referer: String): Call = client.newCall(Request.Builder().url(uri.toASCIIString())
        .header("Range", "bytes=0-4095").header("Referer", referer).build())

    private fun probe(call: Call, bitrate: Int? = null, duration: Long = 0, requireDuration: Boolean = false,
        followUpClient: OkHttpClient = client): Response {
        val start = System.nanoTime()
        val parsed = try {
            call.execute().use { answer ->
                if (answer.code in listOf(401, 403, 404, 410)) return@use Response(Result.Forbidden)
                if (!answer.isSuccessful) return@use Response(Result.Unknown)
                val type = answer.header("Content-Type")
                val header = answer.body?.byteStream()?.let { stream ->
                    val buffer = ByteArray(4096)
                    var read = 0
                    while (read < buffer.size) {
                        val count = stream.read(buffer, read, buffer.size - read)
                        if (count < 0) break
                        read += count
                    }
                    buffer.copyOf(read)
                } ?: return@use Response(Result.Unknown)
                val length = answer.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    ?: answer.header("Content-Length")?.toLongOrNull()?.takeIf { answer.code == 200 }
                val extracted = if (requireDuration || header.startsWithAscii("ftyp", 4) || header.startsWithAscii("OggS") ||
                    header.startsWithAscii("ID3") && AudioHeader.specification(header) == null) {
                    extractRemote(call.request(), header, length, followUpClient)?.takeIf { it.specification.mime.startsWith("audio/") }
                } else null
                val info = extracted?.specification ?: AudioHeader.specification(header)
                val mediaDuration = extracted?.duration ?: duration
                val estimated = estimatedBitrate(length, mediaDuration)
                val rate = extracted?.specification?.bitrate ?: estimated ?: info?.bitrate ?: bitrate
                val tier = info?.tier(rate)
                if (info != null) {
                    Response(Result.Playable, tier, length?.takeIf { it > 0 }, info, rate,
                        estimated = extracted?.specification?.bitrate == null && estimated != null, duration = extracted?.duration)
                } else if (AudioHeader.isLossy(header, type) || type?.startsWith("audio/") == true || header.startsWithAscii("ftyp", 4)) {
                    Response(Result.Unknown, length = length?.takeIf { it > 0 })
                } else Response(Result.Unknown)
            }
        } catch (_: IOException) { Response(Result.Unknown) }
        return parsed.copy(responseMs = (System.nanoTime() - start) / 1_000_000)
    }

    fun netease(uri: URI, bitrate: Int?, duration: Long = 0): Pair<URI, Response> {
        val addressed = NeteaseCdn.preferred(uri)
        val referer = "https://music.163.com/"
        val first = probe(call(addressed, referer), bitrate, duration)
        if (first.result == Result.Playable) {
            NeteaseCdn.reachable(addressed)
            return addressed to first
        }
        if (first.result == Result.Forbidden) return addressed to first
        val twin = NeteaseCdn.alternate(addressed)
        if (twin != null) {
            val second = probe(call(twin, referer), bitrate, duration)
            if (second.result == Result.Playable) {
                NeteaseCdn.reachable(twin)
                return twin to second
            }
        }
        return addressed to first
    }

    fun remote(url: URI, referer: String?, duration: Long, bitrate: Int? = null, importedClient: OkHttpClient? = null): OfficialAudio? {
        val request = Request.Builder().url(url.toASCIIString()).header("Range", "bytes=0-4095").apply {
            referer?.let { header("Referer", it) }
        }.build()
        val http = importedClient ?: client
        val response = probe(http.newCall(request), bitrate, duration, requireDuration = importedClient != null, followUpClient = http)
        if (response.result == Result.Forbidden) return null
        if (duration > 0 && response.duration?.let { !PlaybackDuration.matches(duration, it) } == true) return null
        if (importedClient != null && (response.result != Result.Playable || response.duration == null || duration <= 0)) return null
        return OfficialAudio(url, response.tier, response.length, response.bitrate,
            verified = response.result == Result.Playable, estimatedBitrate = response.estimated,
            specification = response.specification, durationMs = response.duration, responseMs = response.responseMs)
    }

    fun local(url: URI, expectedDuration: Long): OfficialAudio? {
        val file = java.io.File(url)
        if (!file.isFile || file.length() <= 0) return null
        val info = extract { setDataSource(file.path) } ?: return null
        if (expectedDuration > 0 && info.duration?.let { !PlaybackDuration.matches(expectedDuration, it) } == true) return null
        val header = runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(4096)
                AudioHeader.specification(buffer.copyOf(input.read(buffer).coerceAtLeast(0)))
            }
        }.getOrNull()
        val spec = header ?: info.specification
        val knownRate = info.specification.bitrate
        val bitrate = knownRate ?: estimatedBitrate(file.length(), info.duration ?: expectedDuration) ?: spec.bitrate
        return OfficialAudio(url, spec.tier(bitrate), file.length(), bitrate,
            estimatedBitrate = knownRate == null && bitrate != null, specification = spec, durationMs = info.duration)
    }

    private data class Extracted(val specification: AudioSpecification, val duration: Long?)

    private fun extract(open: MediaExtractor.() -> Unit): Extracted? = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.open()
            val format = (0 until extractor.trackCount).asSequence().map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            fun integer(key: String) = if (format.containsKey(key)) format.getInteger(key) else 0
            val bitDepth = integer("bits-per-sample").takeIf { it > 0 } ?: when (integer(MediaFormat.KEY_PCM_ENCODING)) {
                android.media.AudioFormat.ENCODING_PCM_8BIT -> 8
                android.media.AudioFormat.ENCODING_PCM_16BIT -> 16
                android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
                android.media.AudioFormat.ENCODING_PCM_32BIT, android.media.AudioFormat.ENCODING_PCM_FLOAT -> 32
                else -> 0
            }
            val spec = AudioSpecification(requireNotNull(format.getString(MediaFormat.KEY_MIME)),
                integer(MediaFormat.KEY_SAMPLE_RATE), bitDepth, integer(MediaFormat.KEY_CHANNEL_COUNT),
                integer(MediaFormat.KEY_BIT_RATE).takeIf { it > 0 })
            Extracted(spec, if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else null)
        } finally {
            extractor.release()
        }
    }.getOrNull()

    private fun extractRemote(request: Request, prefix: ByteArray, length: Long?, http: OkHttpClient): Extracted? {
        if (length == null || length <= 0) return null
        // Inspect container headers without fetching the whole song. The
        // extractor may seek to the end of an MP4 to locate its sample table.
        val data = object : MediaDataSource() {
            private var start = 0L
            private var bytes = prefix
            private var reads = 0
            override fun getSize() = length
            override fun close() = Unit

            @Synchronized
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (size == 0) return 0
                if (position < 0 || position >= length || Thread.currentThread().isInterrupted) return -1
                if (position !in start until start + bytes.size) {
                    if (++reads > 4) return -1
                    val end = minOf(length - 1, position + 32_767)
                    val next = request.newBuilder().header("Range", "bytes=$position-$end").build()
                    val data = try {
                        http.newCall(next).execute().use { answer ->
                            if (answer.code != 206 || !answer.header("Content-Range").orEmpty().startsWith("bytes $position-")) return -1
                            val input = answer.body?.byteStream() ?: return -1
                            val chunk = ByteArray((end - position + 1).toInt())
                            var count = 0
                            while (count < chunk.size) {
                                val read = input.read(chunk, count, chunk.size - count)
                                if (read <= 0) break
                                count += read
                            }
                            chunk.copyOf(count)
                        }
                    } catch (_: IOException) { return -1 }
                    start = position
                    bytes = data
                }
                val index = (position - start).toInt()
                val count = minOf(size, bytes.size - index)
                if (count <= 0) return -1
                bytes.copyInto(buffer, offset, index, index + count)
                return count
            }
        }
        return data.use { extract { setDataSource(it) } }
    }

    data class Race(val candidate: URI?, val response: Response?, val refused: Set<String>)

    fun race(candidates: List<URI>, referer: String, bitrate: Int?, duration: Long, expected: AudioQuality): Race {
        if (candidates.isEmpty()) return Race(null, null, emptySet())
        val calls = candidates.map { it to call(it, referer) }
        val queue = ExecutorCompletionService<Pair<URI, Response>>(pool)
        val futures = calls.map { (uri, call) -> queue.submit(Callable { uri to probe(call, bitrate, duration) }) }
        val refused = mutableMapOf<String, Int>()
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        var playable: Pair<URI, Response>? = null
        try {
            repeat(futures.size) {
                val left = deadline - System.nanoTime()
                if (left <= 0) return@repeat
                val (uri, answer) = queue.poll(left, TimeUnit.NANOSECONDS)?.get() ?: return@repeat
                if (answer.result == Result.Playable && answer.specification?.hasDecoder() == true) {
                    if (answer.tier == expected) return Race(uri, answer, emptySet())
                    if (playable == null || AudioQualityPolicy.basic.indexOf(answer.tier).let { rank ->
                            rank >= 0 && (playable?.second?.tier == null || rank < AudioQualityPolicy.basic.indexOf(playable?.second?.tier))
                        }) playable = uri to answer
                }
                if (answer.result == Result.Forbidden) {
                    val file = uri.path.substringAfterLast('/')
                    refused[file] = (refused[file] ?: 0) + 1
                    deadline = minOf(deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(1))
                }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.InterruptedIOException("音频探测已取消")
        } finally {
            calls.forEach { it.second.cancel() }
            futures.forEach { it.cancel(false) }
        }
        val files = candidates.groupingBy { it.path.substringAfterLast('/') }.eachCount()
        return Race(playable?.first, playable?.second, refused.filter { (file, count) -> count >= minOf(2, files.getValue(file)) }.keys)
    }
}

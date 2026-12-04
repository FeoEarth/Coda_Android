// SPDX-License-Identifier: AGPL-3.0-or-later
// Stream validation and CDN selection adapted from Coda v0.1.4.
package org.feoearth.coda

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
)

internal data class DetectedQuality(val quality: AudioQuality, val bitrate: Int? = null, val estimated: Boolean = false) {
    val label: String get() = bitrate?.takeIf { it > 0 }?.let {
        quality.label + (if (estimated) " · 约 " else " · ") + (it / 1000) + " kbps"
    } ?: quality.label
}

internal object AudioHeader {
    private fun bits(value: Byte) = value.toInt() and 255

    fun tier(data: ByteArray, mime: String?, rate: Int? = null): AudioQuality? {
        val flac = data.size >= 42 && data.copyOfRange(0, 4).contentEquals("fLaC".toByteArray())
        if (flac) {
            val sampleRate = (bits(data[18]) shl 12) or (bits(data[19]) shl 4) or (bits(data[20]) ushr 4)
            val depth = (((bits(data[20]) and 1) shl 4) or (bits(data[21]) ushr 4)) + 1
            if (sampleRate > 0) return if (sampleRate > 48_000 || depth > 16) AudioQuality.HiRes else AudioQuality.Lossless
        }
        val lossy = data.size >= 4 && (data.copyOfRange(0, 3).contentEquals("ID3".toByteArray()) ||
            bits(data[0]) == 255 && (bits(data[1]) and 224) == 224 ||
            data.copyOfRange(0, 4).contentEquals("OggS".toByteArray())) ||
            data.size >= 12 && data.copyOfRange(4, 8).contentEquals("ftyp".toByteArray())
        if (lossy || mime?.substringBefore(';') in setOf("audio/mpeg", "audio/mp4", "audio/aac", "audio/ogg")) {
            return lossyTier(rate)
        }
        return null
    }

    fun lossyTier(bitrate: Int?): AudioQuality = when {
        bitrate != null && bitrate >= 256_000 -> AudioQuality.Extra
        bitrate != null && bitrate >= 160_000 -> AudioQuality.Higher
        else -> AudioQuality.Standard
    }
}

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
    internal data class Response(val result: Result, val tier: AudioQuality? = null, val length: Long? = null)
    private val client = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).followRedirects(false)
        .followSslRedirects(false).build()
    private val pool = Executors.newFixedThreadPool(12) { task -> Thread(task, "Coda audio probe").apply { isDaemon = true } }

    private fun call(uri: URI, referer: String): Call = client.newCall(Request.Builder().url(uri.toASCIIString())
        .header("Range", "bytes=0-4095").header("Referer", referer).build())

    private fun probe(call: Call, bitrate: Int? = null): Response = try {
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
            val flac = header.size >= 4 && header.copyOf(4).contentEquals("fLaC".toByteArray())
            val media = AudioHeader.tier(header, type, bitrate)
            if (media != null || flac || type?.startsWith("audio/") == true) {
                val length = answer.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    ?: answer.header("Content-Length")?.toLongOrNull()?.takeIf { answer.code == 200 }
                Response(Result.Playable, media, length?.takeIf { it > 0 })
            } else Response(Result.Unknown)
        }
    } catch (_: IOException) { Response(Result.Unknown) }

    fun netease(uri: URI, bitrate: Int?): Response {
        val addressed = NeteaseCdn.preferred(uri)
        val referer = "https://music.163.com/"
        return probe(call(addressed, referer), bitrate).also {
            if (it.result != Result.Unknown) NeteaseCdn.reachable(addressed)
        }
    }

    data class Race(val candidate: URI?, val response: Response?, val refused: Set<String>)

    fun race(candidates: List<URI>, referer: String, bitrate: Int?): Race {
        if (candidates.isEmpty()) return Race(null, null, emptySet())
        val calls = candidates.map { it to call(it, referer) }
        val queue = ExecutorCompletionService<Pair<URI, Response>>(pool)
        val futures = calls.map { (uri, call) -> queue.submit(Callable { uri to probe(call, bitrate) }) }
        val refused = mutableMapOf<String, Int>()
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        try {
            repeat(futures.size) {
                val left = deadline - System.nanoTime()
                if (left <= 0) return@repeat
                val (uri, answer) = queue.poll(left, TimeUnit.NANOSECONDS)?.get() ?: return@repeat
                if (answer.result == Result.Playable) return Race(uri, answer, emptySet())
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
        return Race(null, null, refused.filter { (file, count) -> count >= minOf(2, files.getValue(file)) }.keys)
    }
}

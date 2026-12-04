// NCBL adapted from Coda v0.1.4. See ThirdPartyNotices/NeteasePlaybackLog.md.
package org.feoearth.coda

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.net.ConnectException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

internal object NeteasePlaybackLog {
    enum class Event(val tag: String) { Start("_plv"), Finish("_pld") }
    data class Song(val id: Long, val source: Long, val duration: Int, val quality: AudioQuality?, val fee: Int, val bitrate: Int?)
    private val entropy = SecureRandom()
    private val modulus = BigInteger("fd90bd466ff9bc8a3fec2fbcf263b90d5c564879fa5d7aab89b31c1d5cb4139d", 16)
    private val exponent = BigInteger.valueOf(65537)
    private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    fun upload(song: Song, event: Event, seconds: Int, completed: Boolean, cookies: Map<String, String>) {
        val token = cookies["MUSIC_U"]?.takeIf(String::isNotBlank) ?: throw IOException("网易云音乐未登录")
        val now = System.currentTimeMillis()
        val device = Netease.deviceId
        val version = "3.1.35"
        val metadata = sortedMapOf("JSESSIONID-WYYY" to cookies["JSESSIONID-WYYY"].orEmpty(), "MUSIC_U" to token,
            "__csrf" to cookies["__csrf"].orEmpty(), "NMTID" to cookies["NMTID"].orEmpty(), "WEVNSM" to "1.0.0",
            "WNMCID" to (cookies["WNMCID"] ?: device.take(6).lowercase() + ".$now.01.0"), "_iuqxldmzr_" to "33",
            "_ntes_nnid" to (cookies["_ntes_nnid"] ?: ","), "_ntes_nuid" to cookies["_ntes_nuid"].orEmpty(),
            "appver" to "$version.205293", "channel" to "netease", "clientSign" to cookies["clientSign"].orEmpty(),
            "deviceId" to device, "mode" to "", "ntes_kaola_ad" to "1", "os" to "pc",
            "osver" to "Microsoft-Windows-10-Professional-build-19045-64bit")
        val packet = encode(JSONObject(metadata).toString().toByteArray(), record(song, event, seconds, completed, now, cookies["vipType"].orEmpty()))
        val filename = "op_" + (10_000..99_999).random() + "_0_" + (entropy.nextInt().toLong() and 0xffffffffL).coerceAtLeast(1)
        val boundary = UUID.randomUUID().toString().replace("-", "")
        val requestBody = ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n" +
            "Content-Type: multipart/form-data\r\n\r\n").toByteArray() + packet + "\r\n--$boundary--\r\n".toByteArray()
        val path = "/api/clientlog/encrypt/upload?multiupload=true"
        val request = Request.Builder().url("https://clientlog3.music.163.com$path")
            .header("Referer", "https://music.163.com/di")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/$version")
            .header("Accept-Language", "zh-CN,zh;q=0.8")
            .header("Cookie", (metadata + ("__remember_me" to "true")).entries.joinToString("; ") { it.key + "=" + it.value })
            .post(requestBody.toRequestBody("multipart/form-data; boundary=$boundary".toMediaType())).build()
        val response = try {
            send(request)
        } catch (error: IOException) {
            if (error !is UnknownHostException && error !is ConnectException && error !is SSLHandshakeException) throw error
            send(request.newBuilder().url("https://music.163.com$path").build())
        }
        val accepted = response.optJSONObject("data")?.optJSONArray("successfiles")
        if (response.optInt("code") != 200 || accepted == null || (0 until accepted.length()).none { accepted.optString(it) == filename }) {
            throw IOException("服务器尚未确认接收网易云播放日志")
        }
    }

    private fun send(request: Request): JSONObject = client.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("网易云播放日志上传失败（HTTP " + it.code + "）")
        JSONObject(it.body?.string().orEmpty())
    }

    internal fun record(song: Song, event: Event, seconds: Int, completed: Boolean, now: Long, vip: String): ByteArray {
        val values = sortedMapOf<String, Any>("mode" to "circulation", "download" to 0, "alg" to "",
            "status" to "front", "id" to song.id.toString(), "type" to "song", "is_listentogether" to 0, "source" to "list",
            "is_heart" to 0, "resource_ratio" to "", "resource_time" to song.duration.coerceAtLeast(0), "musiceffect_id" to "",
            "app_mode" to if (event == Event.Start) 2 else 1, "vipType" to vip, "fee" to song.fee, "file" to 4,
            "rightSource" to 0, "sourceId" to song.source.toString(), "sourcetype" to "track",
            "libra_abt" to "", "channel" to "netease", "curStartChannel" to "")
        song.quality?.let { values["bitrate_level"] = it.wire }
        song.bitrate?.takeIf { it > 0 }?.let { values["bitrate"] = it }
        if (event == Event.Finish) {
            val elapsed = seconds.coerceAtLeast(0).coerceAtMost(song.duration.takeIf { it > 0 } ?: Int.MAX_VALUE)
            values["time"] = elapsed
            values["realtime"] = elapsed
            values["end"] = if (completed) "playend" else "interrupt"
        }
        return ((now / 1000).toString() + '\u0001' + event.tag + '\u0001' + JSONObject(values).toString()).toByteArray()
    }

    internal fun encode(
        metadata: ByteArray, body: ByteArray,
        secret: ByteArray = ByteArray(32).also(entropy::nextBytes),
        uuid: ByteArray = ByteBuffer.allocate(16).apply { val id = UUID.randomUUID(); putLong(id.mostSignificantBits); putLong(id.leastSignificantBits) }.array(),
        sequence: Int = entropy.nextInt(65536),
    ): ByteArray {
        require(secret.size == 32 && uuid.size == 16 && metadata.size <= 65_535 - 74 && body.size <= 1_048_576)
        val key = secret.copyOf()
        if (key[0].toInt() and 255 >= 0xa3) key[0] = 0xa2.toByte()
        val wrapped = wrap(key)
        val nonce = uuid.copyOf(12)
        val counter = little32(uuid, 12) ushr 2
        val encrypted = chacha(metadata, wrapped, nonce, counter)
        val compressed = zstd(body)
        val frames = ByteArrayOutputStream()
        var index = sequence
        for (offset in compressed.indices step 0x8000) {
            val chunk = chacha(compressed.copyOfRange(offset, minOf(offset + 0x8000, compressed.size)), key, nonce, counter)
            frames.le(chunk.size, 2)
            frames.le(index++, 4)
            frames.write(chunk)
        }
        return ByteArrayOutputStream().apply {
            write("NCBL".toByteArray())
            le(3, 4)
            le(74 + metadata.size, 2)
            write(uuid)
            write(wrapped)
            le(sequence, 4)
            le(index - 1, 4)
            le(frames.size(), 4)
            le(0x4343, 2)
            le(encrypted.size, 2)
            write(encrypted)
            frames.writeTo(this)
        }.toByteArray()
    }

    private fun zstd(data: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0x28, -75, 0x2f, -3, -96))
        le(data.size, 4)
        var offset = 0
        do {
            val count = minOf(128 * 1024, data.size - offset)
            val last = offset + count == data.size
            le((count shl 3) or if (last) 1 else 0, 3)
            write(data, offset, count)
            offset += count
        } while (!last)
    }.toByteArray()

    private fun ByteArrayOutputStream.le(number: Int, bytes: Int) {
        repeat(bytes) { write(number ushr (it * 8) and 255) }
    }

    internal fun wrap(key: ByteArray): ByteArray = BigInteger(1, key).modPow(exponent, modulus).toByteArray().let { raw ->
        ByteArray(32).apply {
            val take = minOf(raw.size, size)
            raw.copyInto(this, size - take, raw.size - take)
        }
    }

    private fun little32(data: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    internal fun chacha(data: ByteArray, key: ByteArray, nonce: ByteArray, counter: Int): ByteArray {
        val result = ByteArray(data.size)
        val state = intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574) +
            IntArray(8) { little32(key, it * 4) } + intArrayOf(counter, little32(nonce, 0), little32(nonce, 4), little32(nonce, 8))
        fun round(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
            s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 16)
            s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 12)
            s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 8)
            s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
        }
        for (offset in data.indices step 64) {
            state[12] = counter + offset / 64
            val work = state.copyOf()
            repeat(10) {
                round(work, 0, 4, 8, 12); round(work, 1, 5, 9, 13)
                round(work, 2, 6, 10, 14); round(work, 3, 7, 11, 15)
                round(work, 0, 5, 10, 15); round(work, 1, 6, 11, 12)
                round(work, 2, 7, 8, 13); round(work, 3, 4, 9, 14)
            }
            for (i in 0 until minOf(64, data.size - offset)) {
                val word = work[i / 4] + state[i / 4]
                result[offset + i] = (data[offset + i].toInt() xor (word ushr (i % 4 * 8))).toByte()
            }
        }
        return result
    }
}

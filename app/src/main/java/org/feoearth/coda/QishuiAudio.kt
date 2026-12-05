// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda's QishuiAudio.swift and libresoda, with attribution in ThirdPartyNotices.
package org.feoearth.coda

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class QishuiStream(
    val url: URI, val bitrate: Long, val playAuth: String?, val quality: AudioQuality? = null, val bytes: Long? = null,
    val durationMs: Long = 0,
)

internal object QishuiAudio {
    fun key(playAuth: String): ByteArray {
        val input = runCatching { Base64.getDecoder().decode(playAuth.trim()) }.getOrNull() ?: throw InvalidAudio()
        if (input.size < 3 || input.size > 4096) throw InvalidAudio()
        val padding = (input[0].unsigned() xor input[1].unsigned() xor input[2].unsigned()) - 48
        if (padding !in 0..input.size - 2) throw InvalidAudio()
        val encoded = input.copyOfRange(1, input.size - padding)
        val bytes = encoded.mapIndexed { index, value ->
            val previous = when (index) { 0 -> 0xfa; 1 -> 0x55; else -> encoded[index - 2].unsigned() }
            val decoded = (value.unsigned() xor previous) - Integer.bitCount(index) - 21
            val normalized = if (decoded < 0) decoded + 255 else decoded
            if (normalized !in 0..255) throw InvalidAudio()
            normalized.toChar()
        }
        val skip = bytes.firstOrNull()?.digitToIntOrNull(36) ?: throw InvalidAudio()
        if (bytes.size - skip != 33) throw InvalidAudio()
        return ByteArray(16) { index ->
            val high = bytes[1 + index * 2].digitToIntOrNull(16) ?: throw InvalidAudio()
            val low = bytes[2 + index * 2].digitToIntOrNull(16) ?: throw InvalidAudio()
            ((high shl 4) or low).toByte()
        }
    }

    fun decrypt(bytes: ByteArray, output: OutputStream, key: ByteArray) {
        if (key.size != 16) throw InvalidAudio()
        val top = boxes(bytes, 0, bytes.size)
        val movie = top.require("moov")
        val media = top.require("mdat")
        val table = listOf("trak", "mdia", "minf", "stbl").fold(movie) { box, type ->
            boxes(bytes, box.payload, box.end).require(type)
        }
        val children = boxes(bytes, table.payload, table.end)
        val sizes = children.require("stsz")
        val description = children.require("stsd")
        val encryption = (children + boxes(bytes, movie.payload, movie.end)).require("senc")
        if (sizes.payloadLength < 12 || description.payloadLength < 8 || encryption.payloadLength < 8) throw InvalidAudio()

        val fixedSize = read(bytes, sizes.payload + 4)
        val sampleCount = read(bytes, sizes.payload + 8)
        var info = encryption.payload
        val flags = read(bytes, info) and 0xff_ffff
        if (flags and 2L.inv() != 0L || sampleCount !in 1..4_194_304 ||
            sampleCount != read(bytes, info + 4) ||
            fixedSize == 0L && sampleCount > (sizes.payloadLength - 12) / 4
        ) throw InvalidAudio()
        info += 8

        val entry = boxes(bytes, description.payload + 8, description.end).require("enca")
        if (entry.payloadLength < 28) throw InvalidAudio()
        val entryChildren = boxes(bytes, entry.payload + 28, entry.end)
        val protection = (entryChildren + children).findType("sinf")
        val protectionChildren = protection?.let { boxes(bytes, it.payload, it.end) }.orEmpty()
        val format = (protectionChildren + entryChildren).firstOrNull { it.type == "frma" && it.payloadLength >= 4 }
        val original = format?.let { bytes.copyOfRange(it.payload, it.payload + 4) } ?: "mp4a".toByteArray()
        val scheme = protectionChildren.findType("schi")
        val encryptionBox = scheme?.let { boxes(bytes, it.payload, it.end).findType("tenc") }
        val ivLength = encryptionBox?.takeIf { it.payloadLength >= 8 }?.let { bytes[it.payload + 7].unsigned() } ?: 8
        if (ivLength !in listOf(8, 16) || sampleCount > (encryption.end - info) / ivLength) throw InvalidAudio()

        fun writeClear(start: Int, end: Int) {
            val type = entry.start + 4
            if (type in start until end) {
                output.write(bytes, start, type - start)
                output.write(original)
                output.write(bytes, type + 4, end - (type + 4))
            } else output.write(bytes, start, end - start)
        }

        writeClear(0, media.payload)
        var position = media.payload
        for (sample in 0 until sampleCount.toInt()) {
            if (sample % 256 == 0 && Thread.currentThread().isInterrupted) throw InterruptedException()
            val size = if (fixedSize > 0) fixedSize else read(bytes, sizes.payload + 12 + sample * 4)
            if (size !in 1..(media.end - position).toLong() || ivLength > encryption.end - info) throw InvalidAudio()
            val end = position + size.toInt()
            val iv = ByteArray(16)
            bytes.copyInto(iv, 0, info, info + ivLength)
            info += ivLength
            val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            }
            if (flags and 2 == 0L) {
                output.write(cipher.doFinal(bytes, position, size.toInt()))
                position = end
                continue
            }
            if (encryption.end - info < 2) throw InvalidAudio()
            val parts = read(bytes, info, 2).toInt()
            info += 2
            if (parts > (encryption.end - info) / 6) throw InvalidAudio()
            repeat(parts) {
                val clear = read(bytes, info, 2).toInt()
                val protected = read(bytes, info + 2)
                info += 6
                if (clear > end - position || protected > end - position - clear) throw InvalidAudio()
                output.write(bytes, position, clear)
                position += clear
                if (protected > 0) output.write(cipher.update(bytes, position, protected.toInt()))
                position += protected.toInt()
            }
            if (cipher.doFinal().isNotEmpty()) throw InvalidAudio()
            output.write(bytes, position, end - position)
            position = end
        }
        if (position != media.end || info != encryption.end) throw InvalidAudio()
        writeClear(media.end, bytes.size)
    }

    private data class Box(val type: String, val start: Int, val payload: Int, val end: Int) {
        val payloadLength get() = end - payload
    }

    private fun boxes(bytes: ByteArray, start: Int, end: Int): List<Box> {
        val boxes = mutableListOf<Box>()
        var cursor = start
        while (cursor < end) {
            val remaining = end - cursor
            if (remaining < 8 || boxes.size >= 8192) throw InvalidAudio()
            var size = read(bytes, cursor)
            val header = if (size == 1L) 16 else 8
            if (remaining < header) throw InvalidAudio()
            if (size == 1L) size = read(bytes, cursor + 8, 8) else if (size == 0L) size = remaining.toLong()
            if (size < header || size > remaining) throw InvalidAudio()
            val type = String(bytes, cursor + 4, 4, Charsets.US_ASCII)
            val next = cursor + size.toInt()
            boxes.add(Box(type, cursor, cursor + header, next))
            cursor = next
        }
        return boxes
    }

    private fun List<Box>.findType(type: String) = firstOrNull { it.type == type }
    private fun List<Box>.require(type: String) = findType(type) ?: throw InvalidAudio()

    private fun read(bytes: ByteArray, start: Int, length: Int = 4): Long {
        var result = 0L
        for (index in start until start + length) result = (result shl 8) or bytes[index].unsigned().toLong()
        return result
    }

    private fun Byte.unsigned() = toInt() and 255

    private class InvalidAudio : IOException("无法解码汽水音乐授权音频")
}

internal class QishuiAudioCache private constructor(private val cacheDir: File) {
    private val locks = List(4) { Any() }

    fun prepare(stream: QishuiStream, account: Map<String, String>): URI {
        val auth = stream.playAuth ?: return stream.url
        if (!Qishui.validToken(account["sessionid"]) || !Qishui.hasSameSession(account)) throw TrackUnavailable()
        fun checkAccount() {
            checkAudioRequest()
            if (!Qishui.hasSameSession(account)) throw TrackUnavailable("汽水音乐账号已切换")
            ThirdPartyServices.acquire(SignerPurpose.Account, account["userid"])
        }
        checkAccount()
        val key = QishuiAudio.key(auth)
        val id = digestOf(account["sessionid"].orEmpty().toByteArray() +
            stream.url.rawPath.orEmpty().toByteArray() + key)
        return synchronized(locks[(id.hashCode() and Int.MAX_VALUE) % locks.size]) {
            checkAccount()
            prepareFile(stream, key, id, ::checkAccount)
        }
    }

    private fun prepareFile(stream: QishuiStream, key: ByteArray, id: String, checkAccount: () -> Unit): URI {
        val folder = File(cacheDir, "qishui-audio").apply { mkdirs() }
        val output = File(folder, "$id.m4a")
        val threshold = System.currentTimeMillis() - 600_000
        folder.listFiles().orEmpty().filter { it.extension in setOf("m4a", "part") && it.lastModified() < threshold }.forEach(File::delete)
        if (output.isFile && output.length() > 0) {
            output.setLastModified(System.currentTimeMillis())
            return output.toURI()
        }
        val temp = File.createTempFile("pending-", ".part", folder)
        try {
            val connection = stream.url.toURL().openConnection() as HttpURLConnection
            val bytes = try {
                connection.connectTimeout = 8_000
                connection.readTimeout = 12_000
                connection.instanceFollowRedirects = false
                if (connection.responseCode != 200) throw IOException("无法读取汽水音乐授权音频")
                connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(65536)
                    while (true) {
                        checkAccount()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > 48 * 1024 * 1024) throw IOException("授权音频过大")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
            temp.outputStream().buffered().use { QishuiAudio.decrypt(bytes, it, key) }
            checkAccount()
            if (!temp.renameTo(output)) throw TrackUnavailable()
            prune(folder, output)
            return output.toURI()
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    private fun prune(folder: File, retained: File) {
        folder.listFiles().orEmpty().filter { it.extension == "m4a" && it != retained }
            .sortedByDescending(File::lastModified).drop(3).forEach(File::delete)
    }

    companion object {
        private var cache: QishuiAudioCache? = null
        @Synchronized fun obtain(directory: File): QishuiAudioCache =
            cache ?: QishuiAudioCache(directory).also { cache = it }
    }

    private fun digestOf(value: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(value)
        .joinToString("") { "%02x".format(Locale.ROOT, it) }
}

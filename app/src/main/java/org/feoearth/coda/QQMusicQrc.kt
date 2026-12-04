// SPDX-License-Identifier: GPL-3.0-only
// Adapted from Coda v0.1.4's QQMusicLyricDecoder, QQMusicModifiedDES and QRCLyricNormalizer.
// See ThirdPartyNotices/MeloX.md.
package org.feoearth.coda

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.InflaterInputStream

internal object QQMusicQrc {
    private const val MAX_LYRIC_BYTES = 2 * 1024 * 1024
    private val xml = Regex("""<Lyric_1\s+LyricType="([01])"\s+LyricContent="(.*?)"\s*/>""", RegexOption.DOT_MATCHES_ALL)
    private val linePattern = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val wordPattern = Regex("""\(([+-]?\d*),([+-]?\d*)\)""")

    fun parse(payload: JSONObject, encoded: Boolean, originalLrc: String? = null): TrackLyrics {
        val source = field(payload.optString("lyric"), encoded)
            ?.takeIf { it.isNotBlank() } ?: throw IOException("QQ 音乐歌词响应不完整")
        if (source.lineSequence().count { it.isNotBlank() } <= 10 &&
            (source.contains("没有填词的纯音乐") || source.contains("纯音乐，请欣赏"))) {
            return TrackLyrics("", "", "", "", instrumental = true)
        }
        val translation = field(payload.optString("trans"), encoded).orEmpty().lineSequence()
            .filterNot { it.replace(Regex("""\[[^\]]*]"""), "").trim() == "//" }.joinToString("\n")
        val romanization = listOf("roma", "romalrc", "romanization").firstNotNullOfOrNull {
            field(payload.optString(it), encoded)
        }.orEmpty()
        val words = normalize(source)
        val translated = normalize(translation)
        val readings = normalize(romanization)
        return TrackLyrics(originalLrc?.takeIf(String::isNotBlank) ?: words.first,
            translated.first, words.second, readings.first,
            timedTranslation = translated.second, timedRomanization = readings.second)
    }

    internal fun normalize(source: String): Pair<String, String> {
        val plain = mutableListOf<String>()
        val timed = mutableListOf<String>()
        for (raw in source.lineSequence().take(4_000)) {
            val line = raw.trimStart('\uFEFF').trim()
            val row = linePattern.matchEntire(line)
            if (row == null) {
                if (line.isNotBlank()) plain += line
                continue
            }
            val (time, length, content) = row.destructured
            val start = time.toLongOrNull() ?: continue
            val parts = wordPattern.findAll(content).take(1_024).toList()
            val text = wordPattern.replace(content, "")
            plain += "[%02d:%02d.%03d]".format(java.util.Locale.ROOT, start / 60_000, start / 1_000 % 60, start % 1_000) + text
            if (parts.isEmpty()) continue
            val tail = content.substring(parts.last().range.last + 1)
            val detail = buildString {
                append("[$time,$length]")
                var offset = 0
                for (part in parts) {
                    val word = content.substring(offset, part.range.first)
                    val begin = part.groupValues[1]
                    val duration = part.groupValues[2]
                    if (word.isNotEmpty()) append("($begin,$duration,0)").append(word)
                    offset = part.range.last + 1
                }
                if (tail.isNotBlank()) append("(,,0)").append(tail) else append(tail)
            }
            timed += detail
        }
        return plain.joinToString("\n") to timed.joinToString("\n")
    }

    internal fun unwrap(text: String): String =
        xml.findAll(text).firstOrNull()?.groupValues?.get(2)?.let(::entities) ?: text

    private fun field(text: String, encoded: Boolean): String? {
        if (text.isEmpty() || text.length > MAX_LYRIC_BYTES * 2) return null
        if (!encoded || text.startsWith("[")) return entities(text)
        decrypt(text)?.let { return it }
        return runCatching { entities(utf8(Base64.getDecoder().decode(text))) }.getOrNull()
    }

    private fun decrypt(hex: String): String? {
        if (hex.length % 16 != 0 || hex.isEmpty()) return null
        val encrypted = ByteArray(hex.length / 2) { index ->
            val high = hex[index * 2].digitToIntOrNull(16) ?: return null
            val low = hex[index * 2 + 1].digitToIntOrNull(16) ?: return null
            (high * 16 + low).toByte()
        }
        return runCatching {
            val decoded = InflaterInputStream(ByteArrayInputStream(QQModifiedDes.decrypt(encrypted))).use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_LYRIC_BYTES) throw IOException("QQ 音乐歌词超出大小限制")
                    output.write(buffer, 0, count)
                }
                utf8(output.toByteArray())
            }
            val contents = xml.findAll(decoded).toList()
            val lyric = contents.firstOrNull { it.groupValues[1] == "1" } ?: contents.firstOrNull()
            lyric?.groupValues?.get(2)?.let(::entities) ?: decoded.takeIf { it.startsWith("[") }
        }.getOrNull()
    }

    private fun utf8(bytes: ByteArray) = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()

    private fun entities(value: String) = value.replace("&#39;", "'").replace("&apos;", "'").replace("&quot;", "\"")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}

private object QQModifiedDes {
    fun decrypt(encrypted: ByteArray): ByteArray {
        val blocks = ByteBuffer.wrap(encrypted)
        val result = ByteBuffer.allocate(encrypted.size)
        while (blocks.hasRemaining()) {
            var block = reverseWords(blocks.long)
            for (key in keys) block = crypt(block, key)
            result.putLong(reverseWords(block))
        }
        return result.array()
    }

    private fun reverseWords(value: Long): Long =
        (Integer.reverseBytes((value ushr 32).toInt()).toLong() shl 32) or
            (Integer.reverseBytes(value.toInt()).toLong() and 0xffffffffL)

    private fun crypt(block: Long, rounds: LongArray): Long {
        val initial = permute(block, 64, initialPermutation)
        var left = (initial ushr 32).toInt()
        var right = initial.toInt()
        for (key in rounds) {
            val next = left xor feistel(right, key)
            left = right
            right = next
        }
        return permute((right.toLong() shl 32) or (left.toLong() and 0xffffffffL), 64, finalPermutation)
    }

    private fun roundKeys(text: String): LongArray {
        val key = reverseWords(ByteBuffer.wrap(text.toByteArray(Charsets.US_ASCII)).long)
        val selected = permute(key, 64, keyPermutation)
        var left = (selected ushr 28).toInt()
        var right = (selected and 0xfffffffL).toInt()
        return LongArray(rotations.size) { round ->
            val rotation = rotations[round]
            left = ((left shl rotation) or (left ushr (28 - rotation))) and 0xfffffff
            right = ((right shl rotation) or (right ushr (28 - rotation))) and 0xfffffff
            var result = 0L
            for ((index, bit) in keyCompression.withIndex()) {
                // The QQ client indexes the right half at bit - 27, including one zero bit.
                val selectedBit = when {
                    index < 24 -> (left ushr (28 - bit)) and 1
                    bit <= 55 -> (right ushr (55 - bit)) and 1
                    else -> 0
                }
                result = (result shl 1) or selectedBit.toLong()
            }
            result
        }
    }

    private fun feistel(value: Int, key: Long): Int {
        val expanded = permute(value.toLong() and 0xffffffffL, 32, expansion) xor key
        var substituted = 0L
        for (index in sBoxes.indices) {
            val input = ((expanded ushr (42 - index * 6)) and 63).toInt()
            val row = ((input and 32) ushr 4) or (input and 1)
            val column = (input ushr 1) and 15
            substituted = (substituted shl 4) or sBoxes[index][row * 16 + column].toLong()
        }
        return permute(substituted, 32, functionPermutation).toInt()
    }

    private fun permute(value: Long, width: Int, table: IntArray): Long {
        var result = 0L
        for (bit in table) result = (result shl 1) or ((value ushr (width - bit)) and 1L)
        return result
    }

    private val rotations = intArrayOf(
        1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1,
    )

    private val initialPermutation = intArrayOf(
        58, 50, 42, 34, 26, 18, 10, 2, 60, 52, 44, 36, 28, 20, 12, 4,
        62, 54, 46, 38, 30, 22, 14, 6, 64, 56, 48, 40, 32, 24, 16, 8,
        57, 49, 41, 33, 25, 17, 9, 1, 59, 51, 43, 35, 27, 19, 11, 3,
        61, 53, 45, 37, 29, 21, 13, 5, 63, 55, 47, 39, 31, 23, 15, 7,
    )

    private val finalPermutation = intArrayOf(
        40, 8, 48, 16, 56, 24, 64, 32, 39, 7, 47, 15, 55, 23, 63, 31,
        38, 6, 46, 14, 54, 22, 62, 30, 37, 5, 45, 13, 53, 21, 61, 29,
        36, 4, 44, 12, 52, 20, 60, 28, 35, 3, 43, 11, 51, 19, 59, 27,
        34, 2, 42, 10, 50, 18, 58, 26, 33, 1, 41, 9, 49, 17, 57, 25,
    )

    private val keyPermutation = intArrayOf(
        57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18,
        10, 2, 59, 51, 43, 35, 27, 19, 11, 3, 60, 52, 44, 36,
        63, 55, 47, 39, 31, 23, 15, 7, 62, 54, 46, 38, 30, 22,
        14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 28, 20, 12, 4,
    )

    private val keyCompression = intArrayOf(
        14, 17, 11, 24, 1, 5, 3, 28, 15, 6, 21, 10,
        23, 19, 12, 4, 26, 8, 16, 7, 27, 20, 13, 2,
        41, 52, 31, 37, 47, 55, 30, 40, 51, 45, 33, 48,
        44, 49, 39, 56, 34, 53, 46, 42, 50, 36, 29, 32,
    )

    private val expansion = intArrayOf(
        32, 1, 2, 3, 4, 5, 4, 5, 6, 7, 8, 9,
        8, 9, 10, 11, 12, 13, 12, 13, 14, 15, 16, 17,
        16, 17, 18, 19, 20, 21, 20, 21, 22, 23, 24, 25,
        24, 25, 26, 27, 28, 29, 28, 29, 30, 31, 32, 1,
    )

    private val functionPermutation = intArrayOf(
        16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10,
        2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4, 25,
    )

    private val sBoxes = arrayOf(
        intArrayOf(
            14, 4, 13, 1, 2, 15, 11, 8, 3, 10, 6, 12, 5, 9, 0, 7,
            0, 15, 7, 4, 14, 2, 13, 1, 10, 6, 12, 11, 9, 5, 3, 8,
            4, 1, 14, 8, 13, 6, 2, 11, 15, 12, 9, 7, 3, 10, 5, 0,
            15, 12, 8, 2, 4, 9, 1, 7, 5, 11, 3, 14, 10, 0, 6, 13,
        ),
        intArrayOf(
            15, 1, 8, 14, 6, 11, 3, 4, 9, 7, 2, 13, 12, 0, 5, 10,
            3, 13, 4, 7, 15, 2, 8, 15, 12, 0, 1, 10, 6, 9, 11, 5,
            0, 14, 7, 11, 10, 4, 13, 1, 5, 8, 12, 6, 9, 3, 2, 15,
            13, 8, 10, 1, 3, 15, 4, 2, 11, 6, 7, 12, 0, 5, 14, 9,
        ),
        intArrayOf(
            10, 0, 9, 14, 6, 3, 15, 5, 1, 13, 12, 7, 11, 4, 2, 8,
            13, 7, 0, 9, 3, 4, 6, 10, 2, 8, 5, 14, 12, 11, 15, 1,
            13, 6, 4, 9, 8, 15, 3, 0, 11, 1, 2, 12, 5, 10, 14, 7,
            1, 10, 13, 0, 6, 9, 8, 7, 4, 15, 14, 3, 11, 5, 2, 12,
        ),
        intArrayOf(
            7, 13, 14, 3, 0, 6, 9, 10, 1, 2, 8, 5, 11, 12, 4, 15,
            13, 8, 11, 5, 6, 15, 0, 3, 4, 7, 2, 12, 1, 10, 14, 9,
            10, 6, 9, 0, 12, 11, 7, 13, 15, 1, 3, 14, 5, 2, 8, 4,
            3, 15, 0, 6, 10, 10, 13, 8, 9, 4, 5, 11, 12, 7, 2, 14,
        ),
        intArrayOf(
            2, 12, 4, 1, 7, 10, 11, 6, 8, 5, 3, 15, 13, 0, 14, 9,
            14, 11, 2, 12, 4, 7, 13, 1, 5, 0, 15, 10, 3, 9, 8, 6,
            4, 2, 1, 11, 10, 13, 7, 8, 15, 9, 12, 5, 6, 3, 0, 14,
            11, 8, 12, 7, 1, 14, 2, 13, 6, 15, 0, 9, 10, 4, 5, 3,
        ),
        intArrayOf(
            12, 1, 10, 15, 9, 2, 6, 8, 0, 13, 3, 4, 14, 7, 5, 11,
            10, 15, 4, 2, 7, 12, 9, 5, 6, 1, 13, 14, 0, 11, 3, 8,
            9, 14, 15, 5, 2, 8, 12, 3, 7, 0, 4, 10, 1, 13, 11, 6,
            4, 3, 2, 12, 9, 5, 15, 10, 11, 14, 1, 7, 6, 0, 8, 13,
        ),
        intArrayOf(
            4, 11, 2, 14, 15, 0, 8, 13, 3, 12, 9, 7, 5, 10, 6, 1,
            13, 0, 11, 7, 4, 9, 1, 10, 14, 3, 5, 12, 2, 15, 8, 6,
            1, 4, 11, 13, 12, 3, 7, 14, 10, 15, 6, 8, 0, 5, 9, 2,
            6, 11, 13, 8, 1, 4, 10, 7, 9, 5, 0, 15, 14, 2, 3, 12,
        ),
        intArrayOf(
            13, 2, 8, 4, 6, 15, 11, 1, 10, 9, 3, 14, 5, 0, 12, 7,
            1, 15, 13, 8, 10, 3, 7, 4, 12, 5, 6, 11, 0, 14, 9, 2,
            7, 11, 4, 1, 9, 12, 14, 2, 0, 6, 10, 13, 15, 3, 5, 8,
            2, 1, 14, 7, 4, 10, 8, 13, 15, 12, 9, 0, 3, 5, 6, 11,
        ),
    )

    private val keys = arrayOf(roundKeys("!@#)(NHL").reversedArray(), roundKeys("123ZXC!@"),
        roundKeys("!@#)(*$%").reversedArray())
}

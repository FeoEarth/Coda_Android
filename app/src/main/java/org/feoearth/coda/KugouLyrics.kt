// SPDX-License-Identifier: AGPL-3.0-or-later
// Port of Coda's KRC decoder, adapted upstream from Lyricify Lyrics Helper (Apache-2.0).
package org.feoearth.coda

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.zip.InflaterInputStream

internal object KugouLyrics {
    private val key = intArrayOf(0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
        0x51, 0x36, 0x31, 0x2d, 0xce, 0xd2, 0x6e, 0x69)
    private val header = Regex("""^\[(\d+),(\d+)]""")
    private val marker = Regex("""<(\d+),(\d+),\d+>""")
    private val language = Regex("""\[language:([^]]+)]""")

    fun decode(content: String): TrackLyrics {
        if (content.length > 6 * 1024 * 1024) throw IOException("歌词压缩数据过大")
        val data = Base64.getMimeDecoder().decode(content)
        if (!data.take(4).toByteArray().contentEquals("krc1".toByteArray())) throw IOException("酷狗歌词格式无效")
        for (i in 4 until data.size) data[i] = (data[i].toInt() xor key[(i - 4) % key.size]).toByte()
        val source = InflaterInputStream(ByteArrayInputStream(data, 4, data.size - 4)).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var length = input.read(buffer)
            while (length != -1) {
                if (output.size() + length > 4 * 1024 * 1024) throw IOException("酷狗歌词解压数据过大")
                output.write(buffer, 0, length)
                length = input.read(buffer)
            }
            output.toString("UTF-8")
        }
        return parse(source)
    }

    fun parse(source: String): TrackLyrics {
        val annotations = language.find(source)?.groupValues?.get(1)?.let { encoded ->
            runCatching { JSONObject(Base64.getMimeDecoder().decode(encoded).toString(Charsets.UTF_8)) }
                .getOrNull()?.optJSONArray("content").objects()
        }.orEmpty()
        val translation = annotations.firstOrNull { it.optInt("type") == 1 }?.optJSONArray("lyricContent")
        val pronunciation = annotations.firstOrNull { it.optInt("type") == 0 }?.optJSONArray("lyricContent")
        val plain = mutableListOf<String>()
        val timed = mutableListOf<String>()
        val translated = mutableListOf<String>()
        val romanized = mutableListOf<String>()
        for (raw in source.lineSequence()) {
            val line = raw.trim().trimStart('\uFEFF')
            val head = header.find(line) ?: continue
            val start = head.groupValues[1].toLongOrNull()?.takeIf { it < 86400000L } ?: continue
            val words = marker.findAll(line, head.range.last + 1).toList()
            val timestamp = String.format(Locale.ROOT, "[%02d:%02d.%03d]", start / 60000, start / 1000 % 60, start % 1000)
            val lineIndex = plain.size
            val text = words.mapIndexed { index, word ->
                line.substring(word.range.last + 1, words.getOrNull(index + 1)?.range?.first ?: line.length)
            }
            val prefix = line.substring(head.range.last + 1, words.firstOrNull()?.range?.first ?: line.length)
            plain += timestamp + prefix + text.joinToString("")
            val units = words.mapIndexedNotNull { index, word ->
                val offset = word.groupValues[1].toLongOrNull()?.takeIf { it < 86400000L } ?: return@mapIndexedNotNull null
                "(${start + offset},${word.groupValues[2]},0)${text[index]}"
            }
            if (words.isNotEmpty() && prefix.isBlank() && units.size == words.size)
                timed += "[${start},${head.groupValues[2]}]${units.joinToString("")}"
            translation?.optJSONArray(lineIndex)?.optString(0)?.trim()
                ?.takeIf { it.isNotEmpty() && it != "//" }?.let { translated += timestamp + it }
            pronunciation?.optJSONArray(lineIndex)?.let { row ->
                (0 until row.length()).joinToString(" ") { row.optString(it) }.trim()
                    .takeIf { it.isNotEmpty() }?.let { romanized += timestamp + it }
            }
        }
        return TrackLyrics(plain.joinToString("\n"), translated.joinToString("\n"),
            timed.joinToString("\n"), romanized.joinToString("\n"))
    }
}

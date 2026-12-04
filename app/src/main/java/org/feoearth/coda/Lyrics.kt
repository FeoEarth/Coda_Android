// SPDX-License-Identifier: AGPL-3.0-or-later
// Line-timing and credit rules adapted from Coda's TimedLyricParser.swift and LyricsParser.swift.
package org.feoearth.coda

import java.text.Normalizer
import kotlin.math.abs

data class LyricSyllable(val time: Long, val duration: Long, val text: String)

data class LyricLine(
    val time: Long,
    val text: String,
    val translation: String? = null,
    val romanization: String? = null,
    val syllables: List<LyricSyllable> = emptyList(),
    val duration: Long? = null,
)

internal object Lyrics {
    private val timestamp = Regex("""\[(\d{1,4}):([0-5]?\d)(?:[.:](\d{1,3}))?\]""")
    private val offset = Regex("""\[offset:([+-]?\d+)\]""", RegexOption.IGNORE_CASE)
    private val englishCredit = Regex(
        """^(lyrics?|music|words|composed|written|arranged|produced|mixed|mastered|recorded)\s+by\s+\S""",
        RegexOption.IGNORE_CASE,
    )
    private val notices = listOf("未经许可", "未经授权", "未经著作权人", "著作权", "版权所有")
    private val exactRoles = setOf("词", "曲", "鼓", "op", "sp")
    private val roles = listOf(
        "作词", "作曲", "填词", "词曲", "编曲", "编配", "编写", "制作", "监制", "出品", "混音", "缩混",
        "母带", "录音", "吉他", "贝斯", "键盘", "弦乐", "钢琴", "演奏", "发行", "宣传", "策划", "统筹",
        "经纪", "文案", "助理", "厂牌", "设计", "版权", "企划", "出版", "工程", "演唱", "歌手", "原唱",
        "配唱", "作者", "lyric", "compos", "writer", "arrang", "produc", "mix", "master", "record",
        "engineer", "publish", "label", "guitar", "bass", "drum", "keyboard", "piano", "string", "vocal", "artist",
    )

    private val yrcLine = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val yrcSyllable = Regex("""\((\d+),(\d+),\d+\)""")

    fun parse(original: String, translation: String = "", timed: String = "", romanization: String = ""): List<LyricLine> {
        val basic = parseLines(original).filterNot { isCredit(it.text) }
        val precise = timed.lineSequence().mapNotNull(::parseYrcLine).filterNot { isCredit(it.text) }
            .sortedBy(LyricLine::time).toList()
        val primary = precise.ifEmpty { basic }
        val translations = alignAnnotations(primary, basic, parseLines(translation))
        val readings = alignAnnotations(primary, basic, parseLines(romanization))
        return primary.mapIndexed { index, line ->
            line.copy(translation = translations[index], romanization = readings[index])
        }
    }

    private fun alignAnnotations(primary: List<LyricLine>, original: List<LyricLine>, secondary: List<LyricLine>): Map<Int, String> {
        if (primary.isEmpty() || secondary.isEmpty()) return emptyMap()
        fun direct(lines: List<LyricLine>): Map<Int, String> {
            val aligned = mutableMapOf<Int, String>()
            var index = 0
            for (line in secondary) {
                while (index < lines.lastIndex && abs(lines[index + 1].time - line.time) < abs(lines[index].time - line.time)) index++
                if (abs(lines[index].time - line.time) <= 750 && line.text != lines[index].text && line.text != "//") {
                    aligned.putIfAbsent(index, line.text)
                }
            }
            return aligned
        }
        val fallback = direct(primary)
        if (original.isEmpty() || original === primary) return fallback
        val canonical = mutableMapOf<Int, String>()
        val normalized = primary.map { normalizeForAlignment(it.text) }
        var nextIndex = 0
        for ((index, text) in direct(original)) {
            val base = original[index]
            val name = normalizeForAlignment(base.text)
            val candidates = nextIndex until primary.size
            val match = candidates.filter { name.isNotEmpty() && normalized[it] == name && abs(primary[it].time - base.time) <= 5000 }
                .minByOrNull { abs(primary[it].time - base.time) }
                ?: candidates.filter { primary[it].syllables.isNotEmpty() && abs(primary[it].time - base.time) <= 750 }
                    .minByOrNull { abs(primary[it].time - base.time) }
                ?: continue
            canonical[match] = text
            nextIndex = match + 1
        }
        return fallback.filter { (index, text) ->
            (index - 1..index + 1).none { canonical[it]?.let(::normalizeForAlignment) == normalizeForAlignment(text) }
        } + canonical
    }

    private fun normalizeForAlignment(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKD).filter(Char::isLetterOrDigit)

    private fun parseYrcLine(raw: String): LyricLine? {
        val match = yrcLine.matchEntire(raw.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val lineDuration = match.groupValues[2].toLongOrNull() ?: return null
        val content = match.groupValues[3]
        val markers = yrcSyllable.findAll(content).toList()
        if (markers.isEmpty()) return content.trim().takeIf { it.isNotEmpty() }?.let {
            LyricLine(start, it, duration = lineDuration)
        }
        val syllables = markers.mapIndexedNotNull { index, marker ->
            val time = marker.groupValues[1].toLongOrNull() ?: return@mapIndexedNotNull null
            val duration = marker.groupValues[2].toLongOrNull() ?: return@mapIndexedNotNull null
            val end = markers.getOrNull(index + 1)?.range?.first ?: content.length
            val text = content.substring(marker.range.last + 1, end)
            text.takeIf { it.isNotEmpty() }?.let { LyricSyllable(time, duration, it) }
        }
        if (syllables.isEmpty()) return null
        return LyricLine(start, syllables.joinToString("") { it.text }, syllables = syllables, duration = lineDuration)
    }

    private fun parseLines(source: String): List<LyricLine> {
        val correction = offset.find(source)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return source.lineSequence().flatMap { raw ->
            val line = raw.trimStart()
            val times = mutableListOf<MatchResult>()
            var next = 0
            while (true) {
                val match = timestamp.matchAt(line, next) ?: break
                times.add(match)
                next = match.range.last + 1
            }
            val text = line.substring(next).trim()
            if (text.isEmpty()) emptySequence() else times.asSequence().map { time ->
                val (_, minutes, seconds, fraction) = time.groupValues
                val millis = minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fraction.padEnd(3, '0').toLong()
                LyricLine((millis + correction).coerceAtLeast(0), text)
            }
        }.sortedBy(LyricLine::time).toList()
    }

    private fun isCredit(text: String): Boolean {
        if (notices.any(text::contains) || englishCredit.containsMatchIn(text)) return true
        val colon = text.indexOfAny(charArrayOf(':', '：'))
        if (colon < 0 || text.substring(colon + 1).isBlank()) return false
        val label = text.substring(0, colon).lowercase().filterNot(Char::isWhitespace)
        return label.length in 1..24 && (label in exactRoles || roles.any(label::contains))
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Line-timing and credit rules adapted from Coda's TimedLyricParser.swift and LyricsParser.swift.
package org.feoearth.coda


enum class LyricTimingOrigin { Original, Inferred, AlignedSource, Interlude, Unresolved }

data class LyricSyllable(
    val time: Long, val duration: Long, val text: String, val timing: LyricTimingOrigin = LyricTimingOrigin.Original,
    val authoredOnset: Boolean = timing == LyricTimingOrigin.Original,
) {
    internal val wordTimed get() = timing != LyricTimingOrigin.Unresolved
    internal val spokenUnits get() = text.count(Char::isLetterOrDigit)
}

data class LyricLine(
    val time: Long,
    val text: String,
    val translation: String? = null,
    val romanization: String? = null,
    val syllables: List<LyricSyllable> = emptyList(),
    val duration: Long? = null,
)

internal val LyricLine.hasPlayableWordTiming: Boolean
    get() = syllables.isNotEmpty() && !(syllables.any { it.spokenUnits > 0 && !it.wordTimed })

internal data class LyricDocument(
    val lines: List<LyricLine> = emptyList(),
    val plain: String? = null,
    val instrumental: Boolean = false,
) {
    val hasContent get() = lines.isNotEmpty() || plain != null || instrumental
    val hasInferredTiming get() = lines.any { line -> line.hasPlayableWordTiming &&
        line.syllables.any { it.timing == LyricTimingOrigin.Inferred } }
    val type: String get() = when {
        instrumental -> "纯音乐"
        lines.isEmpty() -> "文本歌词"
        lines.filterNot(LyricLine::isInterlude).all { it.hasPlayableWordTiming } &&
            lines.any { !it.isInterlude } -> "逐字歌词"
        lines.any { !it.isInterlude && it.hasPlayableWordTiming } -> "混合逐字歌词"
        else -> "逐行歌词"
    }
}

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

    private val yrcLine = Regex("""^\[([+-]?\d+),([+-]?\d+)](.*)$""")
    private val yrcSyllable = Regex("""\(([+-]?\d*),([+-]?\d*)(?:,[+-]?\d*)?\)""")
    private val krcSyllable = Regex("""<([+-]?\d*),([+-]?\d*),[+-]?\d*>""")
    private val enhancedTimestamp = Regex("""<(\d{1,4}):([0-5]?\d)(?:[.:](\d{1,3}))?>""")
    private val metadataTag = Regex("""^\[[a-zA-Z]+:[^]]*]$""")
    private val instrumentalMarker = Regex("""纯音乐[，, ]*(?:请欣赏)?[。!！.]?|没有填词的纯音乐[，, ]*(?:请欣赏)?[。!！.]?""")

    fun parse(original: String, translation: String = "", timed: String = "", romanization: String = ""): List<LyricLine> =
        document(TrackLyrics(original, translation, timed, romanization)).lines

    fun document(payload: TrackLyrics, duration: Long = 0, allowPlain: Boolean = false): LyricDocument {
        if (payload.instrumental) return LyricDocument(instrumental = true)
        val basic = parseLrcRows(payload.original).filterNot { isCredit(it.text) }
        var detailed = LyricTimelinePreparation.prepare(parseTimedRows(payload.timed).filterNot { isCredit(it.text) }, duration)
        for (fallback in payload.additionalTiming) {
            val valid = LyricTimelinePreparation.prepare(parseTimedRows(fallback, legacyTiming = true).filterNot { isCredit(it.text) }, duration)
            // Prefer authored YRC words and retain independently valid KLYRIC rows.
            detailed = LyricAlignment.mergeProviderRows(valid, detailed).map { row ->
                if (row.hasPlayableWordTiming) row else valid.firstOrNull {
                    it.text == row.text && kotlin.math.abs(it.time - row.time) <= 350 && it.hasPlayableWordTiming
                } ?: row
            }
        }
        val primary = LyricTimelinePreparation.prepare(LyricAlignment.mergeProviderRows(basic, detailed), duration)
        if (primary.size == 1 && instrumentalMarker.matches(primary.single().text.trim())) return LyricDocument(instrumental = true)
        val translations = LyricAlignment.annotations(primary, basic, parseLrcRows(payload.translation), 750) +
            LyricAlignment.annotations(primary, emptyList(), parseTimedRows(payload.timedTranslation), 180)
        val readings = LyricAlignment.annotations(primary, basic, parseLrcRows(payload.romanization), 750) +
            LyricAlignment.annotations(primary, emptyList(), parseTimedRows(payload.timedRomanization), 180)
        val japanese = LyricRomanization.isJapanese(primary.map(LyricLine::text))
        val lines = primary.mapIndexed { index, line ->
            line.copy(translation = translations[index],
                romanization = readings[index] ?: if (japanese) LyricRomanization.kana(line.text) else null)
        }
        val plain = if (lines.isEmpty() && allowPlain) {
            payload.original.lineSequence().map { it.trim().trimStart('\uFEFF') }
                .filterNot { metadataTag.matches(it) || isCredit(it) }.take(4_000).joinToString("\n")
                .trim().takeIf { it.isNotEmpty() && !it.startsWith("{") && !it.startsWith("<") }
        } else null
        return LyricDocument(lines, plain)
    }

    internal fun parseTimedRows(source: String, legacyTiming: Boolean = false): List<LyricLine> = source.lineSequence().mapNotNull { raw ->
        val row = yrcLine.matchEntire(raw.trimStart('\uFEFF').trim()) ?: return@mapNotNull null
        val start = row.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val duration = row.groupValues[2].toLongOrNull() ?: return@mapNotNull null
        val content = row.groupValues[3]
        val relativeMarkers = krcSyllable.findAll(content).take(1_024).toList()
        val marks = relativeMarkers.ifEmpty { yrcSyllable.findAll(content).take(1_024).toList() }
        val starts = marks.mapNotNull { it.groupValues[1].toLongOrNull() }
        val legacyRelative = legacyTiming && start > 500 && starts.isNotEmpty() && starts.min() in 0..300 &&
            duration in 1..120_000 && starts.all { it in 0..duration }
        val relative = relativeMarkers.isNotEmpty() || legacyRelative
        val prefix = marks.firstOrNull()?.range?.first?.let { content.substring(0, it) }.orEmpty()
        val words = marks.mapIndexed { index, marker ->
            val time = marker.groupValues[1].toLongOrNull()?.takeIf { it in 0..86_400_000 }
            val length = marker.groupValues[2].toLongOrNull() ?: -1
            val next = marks.getOrNull(index + 1)?.range?.first ?: content.length
            LyricSyllable(if (time == null) -1 else if (relative) start + time else time, length,
                content.substring(marker.range.last + 1, next))
        }.filter { it.text.isNotEmpty() }
        val text = if (marks.isEmpty()) content.trim() else (prefix + words.joinToString("") { it.text }).trim()
        val parts = if (prefix.isBlank()) words else listOf(LyricSyllable(start, 0, prefix, LyricTimingOrigin.Unresolved)) + words
        if (text.isEmpty()) null else LyricLine(start, text, syllables = parts, duration = duration)
    }.take(4_000).sortedBy(LyricLine::time).toList()

    internal fun parseLrcRows(source: String): List<LyricLine> {
        val correction = offset.find(source)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return source.lineSequence().flatMap { raw ->
            val line = raw.trimStart('\uFEFF').trimStart()
            val times = mutableListOf<MatchResult>()
            var next = 0
            while (true) {
                val match = timestamp.matchAt(line, next) ?: break
                times.add(match)
                next = match.range.last + 1
            }
            val content = line.substring(next).trim()
            val text = enhancedTimestamp.replace(content, "").trim()
            if (text.isEmpty()) emptySequence() else times.asSequence().mapIndexed { index, time ->
                val start = (milliseconds(time) + correction).coerceAtLeast(0)
                val marks = if (index == 0) enhancedTimestamp.findAll(content).take(1_024).toList() else emptyList()
                val words = if (marks.firstOrNull()?.range?.first != 0) emptyList() else marks.mapIndexedNotNull { i, marker ->
                    val wordStart = (milliseconds(marker) + correction).coerceAtLeast(0)
                    val following = marks.getOrNull(i + 1)
                    val part = content.substring(marker.range.last + 1, following?.range?.first ?: content.length)
                    if (part.isEmpty()) null else LyricSyllable(wordStart,
                        following?.let { milliseconds(it) - milliseconds(marker) } ?: 0, part)
                }
                LyricLine(start, text, syllables = words)
            }
        }.take(4_000).sortedBy(LyricLine::time).toList()
    }

    private fun milliseconds(stamp: MatchResult): Long {
        val (_, minutes, seconds, fraction) = stamp.groupValues
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fraction.padEnd(3, '0').toLong()
    }

    private fun isCredit(text: String): Boolean {
        if (notices.any(text::contains) || englishCredit.containsMatchIn(text)) return true
        val colon = text.indexOfAny(charArrayOf(':', '：'))
        if (colon < 0 || text.substring(colon + 1).isBlank()) return false
        val label = text.substring(0, colon).lowercase().filterNot(Char::isWhitespace)
        return label.length in 1..24 && (label in exactRoles || roles.any(label::contains))
    }
}

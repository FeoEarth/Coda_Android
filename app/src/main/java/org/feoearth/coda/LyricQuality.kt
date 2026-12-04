// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import kotlin.math.abs

internal data class LyricQuality(
    val wordCoverage: Double,
    val completeness: Double,
    val timeline: Double,
    val annotations: Double,
    val lineCount: Int,
) {
    val score get() = if (lineCount == 0) 0.0 else
        24 * wordCoverage + 8 * completeness + 5 * timeline + 3 * annotations

    val high get() = wordCoverage >= .86 && completeness >= .74 && timeline >= .85 && lineCount >= 4

    companion object {
        fun evaluate(document: LyricDocument, duration: Long): LyricQuality {
            val lines = document.lines.filterNot(LyricLine::isInterlude)
            if (lines.isEmpty()) return LyricQuality(0.0, 0.0, 0.0, 0.0, 0)
            val chars = lines.map { line -> line.text.count(Char::isLetterOrDigit).coerceAtLeast(1) }
            val characterCount = chars.sum()
            val timed = lines.indices.sumOf { index ->
                val row = lines[index]
                if (!row.hasPlayableWordTiming || (row.syllables.size == 1 && chars[index] > 2)) 0.0
                else row.syllables.sumOf { word ->
                    word.spokenUnits * when (word.timing) {
                        LyricTimingOrigin.Original, LyricTimingOrigin.AlignedSource -> 1.0
                        LyricTimingOrigin.Inferred -> .62
                        else -> 0.0
                    }
                }
            }
            val length = lines.last().time - lines.first().time
            val textCoverage = minOf(1.0, characterCount / (duration.takeIf { it > 0 }?.times(.00048) ?: 35.0).coerceAtLeast(10.0))
            val span = if (duration > 0) minOf(1.0, length / (duration * .62)) else minOf(1.0, length / 20_000.0)
            val repeatStarts = lines.zipWithNext().count { (a, b) -> b.time == a.time && (a.duration == null || b.duration == null) }
            val endWithinTrack = duration <= 0 || lines.last().time <= duration + 2_000
            val timing = (1.0 - repeatStarts.toDouble() / lines.size) * if (endWithinTrack) 1.0 else .55
            val annotations = lines.count { !it.translation.isNullOrBlank() } * .65 +
                lines.count { !it.romanization.isNullOrBlank() } * .35
            return LyricQuality((timed / characterCount).coerceAtMost(1.0), .60 * textCoverage + .40 * span, timing,
                annotations / lines.size, lines.size)
        }
    }
}

internal data class LyricSelection(
    val source: LyricSource,
    val recording: Track?,
    val document: LyricDocument,
    val match: LyricMatch,
    val quality: LyricQuality,
    val supplementalSources: Set<LyricSource> = emptySet(),
) {
    val score get() = match.score + quality.score + if (document.lines.isNotEmpty()) 5 else 0
    val canFinishEarly get() = (match.confidence == LyricConfidence.Direct && document.instrumental) ||
        (match.confidence in setOf(LyricConfidence.Direct, LyricConfidence.Recording) && quality.high &&
            document.lines.none { line -> line.syllables.any { !it.wordTimed && it.spokenUnits > 0 } })
}

internal object LyricFusion {
    private data class Anchor(val primary: Int, val secondary: Int, val offset: Long)

    private fun anchors(primary: List<LyricLine>, secondary: List<LyricLine>): List<Anchor> {
        val a = LyricAlignment.keys(primary)
        val b = LyricAlignment.keys(secondary)
        val result = mutableListOf<Anchor>()
        var next = 0
        for (index in primary.indices) {
            if (a[index].length < 2) continue
            val match = LyricAlignment.nearby(secondary, primary[index].time, 2_500)
                .filter { it >= next && a[index] == b[it] }.minByOrNull { abs(primary[index].time - secondary[it].time) }
                ?: continue
            result += Anchor(index, match, primary[index].time - secondary[match].time)
            next = match + 1
        }
        if (result.size < 3 || result.size * 2 < minOf(primary.size, secondary.size)) return emptyList()
        val median = result.map(Anchor::offset).sorted()[result.size / 2]
        if (abs(median) > 1_500) return emptyList()
        val reliable = result.filter { abs(it.offset - median) <= 240 }
        return reliable.takeIf { it.size >= 3 && it.size * 5 >= result.size * 4 }.orEmpty()
    }

    fun agrees(primary: LyricDocument, secondary: LyricDocument): Boolean =
        anchors(primary.lines, secondary.lines).isNotEmpty()

    private data class Span(val start: Int, val end: Int, val word: LyricSyllable)

    private fun spans(words: List<LyricSyllable>, trim: Int): List<Span> {
        var index = -trim
        return words.map { token ->
            val end = index + token.text.length
            Span(index, end, token).also { index = end }
        }
    }

    private fun borrowTiming(owner: LyricLine, donor: LyricLine, offset: Long): List<LyricSyllable> {
        if (owner.isInterlude || owner.text.trim() != donor.text.trim() || !donor.hasPlayableWordTiming) return owner.syllables
        val supplied = donor.syllables.map { unit ->
            unit.copy(time = unit.time + offset, timing = if (unit.timing == LyricTimingOrigin.Original)
                LyricTimingOrigin.AlignedSource else unit.timing, authoredOnset = false)
        }
        if (supplied.any { it.spokenUnits > 0 && it.time < 0 }) return owner.syllables
        if (owner.syllables.isEmpty()) {
            return supplied.takeIf { parts -> parts.none { it.spokenUnits > 0 && it.timing == LyricTimingOrigin.Inferred } }
                ?: emptyList()
        }
        val local = spans(owner.syllables, owner.syllables.joinToString("") { it.text }.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0))
        val external = spans(supplied, supplied.joinToString("") { it.text }.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0))
        val original = local.filter { it.word.timing == LyricTimingOrigin.Original && it.word.spokenUnits > 0 }
        val evidence = original.mapNotNull { stem ->
            external.firstOrNull { it.start == stem.start && it.end == stem.end && it.word.wordTimed }
                ?.let { abs(it.word.time - stem.word.time) }
        }
        if (evidence.any { it > 260 } || original.isNotEmpty() && evidence.isEmpty()) return owner.syllables
        return local.flatMap { span ->
            if (span.word.timing in setOf(LyricTimingOrigin.Original, LyricTimingOrigin.AlignedSource) || span.word.spokenUnits == 0)
                return@flatMap listOf(span.word)
            val replacement = external.filter { it.start >= span.start && it.end <= span.end }
            val complete = replacement.firstOrNull()?.start == span.start && replacement.lastOrNull()?.end == span.end &&
                replacement.joinToString("") { it.word.text } == span.word.text &&
                replacement.all { it.word.timing == LyricTimingOrigin.AlignedSource || it.word.spokenUnits == 0 }
            if (!complete) return@flatMap listOf(span.word)
            val matched = replacement.map(Span::word)
            if (!span.word.authoredOnset) matched else {
                val first = matched.first()
                val end = first.time + first.duration
                if (abs(first.time - span.word.time) > 120 || end <= span.word.time) listOf(span.word)
                else listOf(first.copy(time = span.word.time, duration = end - span.word.time, authoredOnset = true)) + matched.drop(1)
            }
        }
    }

    fun supplement(primary: LyricSelection, secondary: LyricSelection, duration: Long): LyricSelection {
        if (primary.match.confidence == LyricConfidence.Metadata || secondary.match.confidence == LyricConfidence.Metadata)
            return primary
        val lines = primary.document.lines
        val other = secondary.document.lines
        val matches = anchors(lines, other)
        if (matches.isEmpty()) return primary
        val offset = matches.map(Anchor::offset).sorted()[matches.size / 2]
        val merged = lines.toMutableList()
        for (anchor in matches) {
            val old = lines[anchor.primary]
            val extra = other[anchor.secondary]
            val words = if (abs(anchor.offset - offset) <= 120) borrowTiming(old, extra, offset) else old.syllables
            merged[anchor.primary] = old.copy(translation = old.translation ?: extra.translation,
                romanization = old.romanization ?: extra.romanization, syllables = words)
        }
        val currentKeys = LyricAlignment.keys(lines)
        for ((left, right) in matches.zipWithNext()) {
            // A missing line must be bracketed by two consecutive aligned
            // lines and have space in the timeline at its own aligned time.
            if (right.primary != left.primary + 1 || right.secondary - left.secondary !in 2..3 ||
                abs(left.offset - right.offset) > 180) continue
            for (index in left.secondary + 1 until right.secondary) {
                val item = other[index]
                val time = item.time + offset
                val key = LyricTextIdentity.key(item.text)
                if (key.isEmpty() || key in currentKeys ||
                    time <= lines[left.primary].time + 200 || time >= lines[right.primary].time - 200) continue
                if (item.syllables.any { it.time + offset < 0 }) continue
                merged += item.copy(time = time, syllables = item.syllables.map { word ->
                    word.copy(time = word.time + offset, timing = if (word.timing == LyricTimingOrigin.Original)
                        LyricTimingOrigin.AlignedSource else word.timing, authoredOnset = false)
                })
            }
        }
        if (merged == lines) return primary
        val document = primary.document.copy(lines = LyricTimelinePreparation.prepare(merged.sortedBy(LyricLine::time), duration))
        if (document == primary.document) return primary
        return primary.copy(document = document, quality = LyricQuality.evaluate(document, duration),
            supplementalSources = primary.supplementalSources + secondary.source)
    }
}

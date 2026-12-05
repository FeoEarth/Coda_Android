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
    private data class Alignment(val links: List<LyricAlignment.Link>, val offset: Long)

    private fun align(primary: List<LyricLine>, secondary: List<LyricLine>): Alignment? {
        val exact = LyricAlignment.exact(primary, secondary, 2_500, minKeyLength = 2)
        if (exact.size < 3 || exact.size * 2 < minOf(primary.size, secondary.size)) return null
        val median = exact.map { it.offset(primary, secondary) }.sorted()[exact.size / 2]
        if (abs(median) > 1_500) return null
        val reliable = LyricAlignment.exact(primary, secondary, 240, offset = median, minKeyLength = 2)
        if (reliable.size < 3 || reliable.size * 5 < exact.size * 4) return null
        return Alignment(LyricAlignment.includingVariants(primary, secondary, reliable, 350), median)
    }

    fun agrees(primary: LyricDocument, secondary: LyricDocument): Boolean =
        align(primary.lines, secondary.lines) != null

    fun supplement(primary: LyricSelection, secondary: LyricSelection, duration: Long): LyricSelection {
        if (primary.match.confidence == LyricConfidence.Metadata || secondary.match.confidence == LyricConfidence.Metadata)
            return primary
        val lines = primary.document.lines
        val other = secondary.document.lines
        val (matches, offset) = align(lines, other) ?: return primary
        val merged = lines.toMutableList()
        for (anchor in matches) {
            val old = lines[anchor.primary]
            val extra = other[anchor.secondary]
            val words = if (abs(anchor.offset(lines, other) - offset) <= 120) {
                LyricAlignment.borrowTiming(old, extra, offset)
            } else old.syllables
            val reading = old.romanization?.takeIf(String::isNotBlank) ?: extra.romanization?.takeIf {
                LyricTextIdentity.key(old.text) == LyricTextIdentity.key(extra.text)
            }
            merged[anchor.primary] = old.copy(translation = old.translation?.takeIf(String::isNotBlank) ?: extra.translation,
                romanization = reading, syllables = words)
        }
        for ((left, right) in matches.zipWithNext()) {
            // An unpaired row requires space between two aligned occurrences.
            if (right.primary != left.primary + 1 || right.secondary - left.secondary !in 2..3 ||
                abs(left.offset(lines, other) - right.offset(lines, other)) > 180) continue
            for (index in left.secondary + 1 until right.secondary) {
                val item = other[index]
                if (LyricTextIdentity.key(item.text).isEmpty() ||
                    !LyricAlignment.fitsGap(item, offset, lines[left.primary], lines[right.primary])) continue
                if (item.syllables.any { it.time + offset < 0 }) continue
                merged += item.copy(time = item.time + offset, syllables = item.syllables.map { word ->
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

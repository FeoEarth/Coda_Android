// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import kotlin.math.abs

private const val MaximumTime = 86_400_000L
private val interlude = Regex("""^[.…．。]{3,}$|^…{1,2}$""")
internal val LyricLine.isInterlude: Boolean get() = interlude.matches(text.trim().filterNot(Char::isWhitespace))

internal object LyricTimelinePreparation {
    fun prepare(input: List<LyricLine>, duration: Long = 0): List<LyricLine> {
        val lastValid = if (duration > 0) minOf(MaximumTime, duration.coerceAtMost(MaximumTime) + 10_000) else MaximumTime
        val cleaned = input.asSequence().filter { it.time in 0..lastValid && it.text.isNotBlank() }
            .take(4_000).map { repair(it, lastValid) }.sortedBy(LyricLine::time).toList()
        val unique = cleaned.groupBy(LyricLine::time).values.flatMap { group ->
            // Keep simultaneous voices. Only remove identical copies at the same timestamp.
            group.groupBy(LyricLine::text).values.map { duplicates ->
                val best = duplicates.maxBy { it.syllables.size }
                best.copy(
                    translation = best.translation ?: duplicates.firstNotNullOfOrNull(LyricLine::translation),
                    romanization = best.romanization ?: duplicates.firstNotNullOfOrNull(LyricLine::romanization),
                )
            }
        }
        return unique.mapIndexed { index, line ->
            if (!line.isInterlude) return@mapIndexed line
            val next = (index + 1 until unique.size).firstOrNull { unique[it].time > line.time }
                ?.let { unique[it].time } ?: duration.takeIf { it > line.time }
            val gap = next?.minus(line.time)
            val authored = line.duration?.takeIf { it >= 350 && (gap == null || it <= gap + 250) }
            val length = (authored ?: gap)?.takeIf { it >= 350 && it <= 120_000 }
            line.copy(duration = length, syllables = if (length == null) emptyList()
                else listOf(LyricSyllable(line.time, length, line.text, LyricTimingOrigin.Interlude)))
        }
    }

    private fun repair(line: LyricLine, lastValid: Long): LyricLine {
        val authoredEnd = line.duration?.takeIf { it in 1..120_000 }
            ?.let { line.time + it }?.takeIf { it <= lastValid }
        val basic = line.copy(duration = authoredEnd?.minus(line.time), syllables = emptyList())
        if (line.isInterlude || line.syllables.isEmpty()) return basic
        // The words must reconstruct the original. Missing text or a missing
        // start has no reliable per-glyph mapping; retain the entire row.
        if (line.syllables.joinToString("") { it.text }.trim() != line.text.trim()) return basic

        val words = line.syllables
        val envelope = authoredEnd?.let { end ->
            val slack = ((end - line.time) / 4).coerceIn(120, 900)
            (line.time - slack)..(end + slack)
        }
        fun withinAudio(word: LyricSyllable) = word.time in 0..lastValid
        fun known(word: LyricSyllable) = word.wordTimed && withinAudio(word) &&
            (word.duration in 1..(lastValid - word.time) || word.spokenUnits == 0 && word.duration == 0L)
        val positive = words.filter { known(it) && it.spokenUnits > 0 }
        val ambiguousStarts = words.filter { it.spokenUnits > 0 }.groupingBy(LyricSyllable::time).eachCount()
        val envelopeConfirmed = envelope != null && positive.count { it.time in envelope } * 2 > positive.size
        val checked = words.mapIndexed { index, word ->
            val previous = words.getOrNull(index - 1)?.takeIf(::known)
            val following = words.getOrNull(index + 1)?.takeIf(::known)
            val outside = envelopeConfirmed && word.time !in requireNotNull(envelope)
            // A reversal is only rejected when both surrounding starts
            // contradict it and the proposed note does not overlap either.
            val displaced = previous != null && following != null && previous.time <= following.time &&
                (word.time + word.duration.coerceAtLeast(0) < previous.time ||
                    word.time > following.time + following.duration && word.time >= previous.time + previous.duration)
            if (known(word) && !outside && !displaced) word else word.copy(
                timing = LyricTimingOrigin.Unresolved, authoredOnset = word.authoredOnset && withinAudio(word) && !outside &&
                    !displaced && ambiguousStarts.getOrDefault(word.time, 0) <= 1,
            )
        }.toMutableList()

        recoverIntervals(checked, line.time, authoredEnd)
        val voiced = checked.filter { it.wordTimed && it.spokenUnits > 0 }
        val first = voiced.minOfOrNull(LyricSyllable::time) ?: return basic.copy(syllables = checked)
        val end = voiced.maxOf { it.time + it.duration }
        val start = when {
            first < line.time && voiced.size > 1 && (authoredEnd == null || voiced.count { it.time < line.time } * 2 >= voiced.size) -> first
            first > line.time && authoredEnd != null && first > authoredEnd && voiced.size > 1 -> first
            else -> line.time
        }
        if (end <= start) return basic.copy(syllables = checked.map { it.copy(timing = LyricTimingOrigin.Unresolved) })
        val last = maxOf(authoredEnd ?: end, end)
        val phrases = buildList<LyricSyllable> {
            for (word in checked) {
                val previous = lastOrNull()
                if (word.wordTimed && word.duration > 0 && previous?.timing == word.timing &&
                    previous.time == word.time && previous.duration == word.duration) {
                    this[lastIndex] = previous.copy(text = previous.text + word.text)
                } else add(word)
            }
        }
        return line.copy(time = start, duration = last - start, syllables = phrases)
    }

    private fun recoverIntervals(words: MutableList<LyricSyllable>, start: Long, end: Long?) {
        val adjacent = words.filter { it.spokenUnits > 0 }.zipWithNext().filter { (left, right) ->
            left.wordTimed && right.wordTimed && left.timing != LyricTimingOrigin.Inferred && right.timing != LyricTimingOrigin.Inferred
        }
        val continuous = adjacent.size >= 3 &&
            adjacent.count { (left, right) -> abs(left.time + left.duration - right.time) <= 2 } * 5 >= adjacent.size * 4
        var index = 0
        while (index < words.size) {
            val word = words[index]
            if (word.wordTimed || word.spokenUnits == 0) {
                index++
                continue
            }
            var stop = index + 1
            while (stop < words.size && (!words[stop].wordTimed || words[stop].spokenUnits == 0)) stop++
            val before = words.subList(0, index).lastOrNull { it.wordTimed && it.spokenUnits > 0 }
            val after = words.getOrNull(stop)
            val interval = words.subList(index, stop)
            val measured = listOfNotNull(before, after).filter { it.timing != LyricTimingOrigin.Inferred }
            val units = interval.sumOf(LyricSyllable::spokenUnits)
            if (measured.isNotEmpty() && units > 0) {
                val leftBound = before?.let { it.time + it.duration } ?: start
                val knownStarts = interval.filter { it.spokenUnits > 0 }.map(LyricSyllable::time)
                val right = after?.time ?: end
                if (right != null && right > leftBound && (before != null || end != null)) {
                    val pace = measured.sortedBy { it.duration.toDouble() / it.spokenUnits }
                        .let { values -> values[values.size / 2] }.let { it.duration.toDouble() / it.spokenUnits }
                    // Preserve a real start inside the gap. Repeated or
                    // absent anchors cannot be used to claim authentic starts.
                    val first = knownStarts.first()
                    val hasFirstOnset = interval.first { it.spokenUnits > 0 }.authoredOnset
                    val left = first.takeIf { hasFirstOnset && it in leftBound until right } ?: leftBound
                    val available = right - left
                    val typical = pace * units
                    val voiced = interval.filter { it.spokenUnits > 0 }
                    val individualAnchors = voiced.all(LyricSyllable::authoredOnset) && knownStarts.all { it in left until right } &&
                        knownStarts.zipWithNext().all { (a, b) -> a < b }
                    // Some providers delimit every sung note with the next
                    // onset. If that pattern is established and the missing
                    // note has its own matching onset, the following onset
                    // also bounds a sustained note, regardless of its length.
                    val explicitBoundary = continuous && voiced.size == 1 && before != null && after != null &&
                        voiced.single().duration == 0L && hasFirstOnset && abs(first - leftBound) <= 2 && first >= 0 &&
                        end != null && right <= end
                    val consistent = available >= voiced.size &&
                        (explicitBoundary || available.toDouble() in (typical * .33)..(typical * 2.4))
                    if (consistent) {
                        var consumed = 0
                        var singer = 0
                        for (position in index until stop) {
                            val entry = words[position]
                            if (entry.wordTimed || entry.spokenUnits == 0) continue
                            val at = if (individualAnchors) knownStarts[singer] else left + available * consumed / units
                            consumed += entry.spokenUnits
                            val next = if (individualAnchors) knownStarts.getOrNull(singer + 1) ?: right
                                else left + available * consumed / units
                            singer++
                            if (next > at) words[position] = entry.copy(time = at, duration = next - at,
                                timing = LyricTimingOrigin.Inferred, authoredOnset = entry.authoredOnset && at == entry.time)
                        }
                    }
                }
            }
            index = stop
        }
    }
}

internal object LyricAlignment {
    /** Binary search followed by a narrow local scan, including simultaneous lines. */
    fun nearby(lines: List<LyricLine>, time: Long, tolerance: Long): IntRange {
        var low = 0
        var high = lines.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (lines[mid].time < time - tolerance) low = mid + 1 else high = mid
        }
        val start = low
        while (low < lines.size && lines[low].time <= time + tolerance) low++
        return start until low
    }

    fun keys(lines: List<LyricLine>) = lines.map { LyricTextIdentity.key(it.text) }

    fun mergeProviderRows(base: List<LyricLine>, timed: List<LyricLine>): List<LyricLine> {
        if (base.isEmpty()) return timed
        if (timed.isEmpty()) return base
        val keys = keys(base)
        val used = mutableSetOf<Int>()
        val detailed = timed.map { row ->
            val label = LyricTextIdentity.key(row.text)
            val index = nearby(base, row.time, 4_000).filter { it !in used && label.isNotEmpty() && keys[it] == label }
                .minByOrNull { abs(base[it].time - row.time) }
            if (index != null) {
                used += index
                row
            } else {
                val fuller = nearby(base, row.time, 300).firstOrNull {
                    it !in used && label.length >= 2 && keys[it] != label && keys[it].contains(label) &&
                        label.length * 2 >= keys[it].length
                }
                // A provider can split a duet or break the LRC line into two. Only
                // replace a truncated row when no adjoining timed row supplies it.
                if (fuller != null) {
                    val nearby = nearby(timed, row.time, 2_500)
                    val split = nearby.any { other ->
                        val part = LyricTextIdentity.key(timed[other].text)
                        part.isNotEmpty() && (label + part == keys[fuller] || part + label == keys[fuller])
                    }
                    used += fuller
                    if (split) row else row.copy(text = base[fuller].text, syllables = emptyList())
                } else row
            }
        }
        val timedKeys = keys(timed)
        val remaining = base.filterIndexed { index, line ->
            index !in used && nearby(timed, line.time, 25).none { timedKeys[it] == keys[index] && keys[index].isNotEmpty() }
        }
        return (detailed + remaining).sortedBy(LyricLine::time)
    }

    fun annotations(
        primary: List<LyricLine>, original: List<LyricLine>, secondary: List<LyricLine>, tolerance: Long,
    ): Map<Int, String> {
        if (primary.isEmpty() || secondary.isEmpty()) return emptyMap()
        fun direct(rows: List<LyricLine>): Map<Int, String> = buildMap {
            for (line in secondary) {
                val index = nearby(rows, line.time, tolerance).minByOrNull { abs(rows[it].time - line.time) } ?: continue
                if (line.text != rows[index].text && line.text != "//") putIfAbsent(index, line.text)
            }
        }
        val fallback = direct(primary)
        if (original.isEmpty()) return fallback
        val primaryKeys = keys(primary)
        var nextIndex = 0
        val canonical = buildMap {
            for ((index, value) in direct(original)) {
                val base = original[index]
                val key = LyricTextIdentity.key(base.text)
                val match = nearby(primary, base.time, 5_000).filter {
                    it >= nextIndex && key.isNotEmpty() && primaryKeys[it] == key
                }.minByOrNull { abs(primary[it].time - base.time) } ?: continue
                put(match, value)
                nextIndex = match + 1
            }
        }
        return fallback.filter { (index, value) -> (index - 1..index + 1).none { canonical[it] == value } } + canonical
    }
}

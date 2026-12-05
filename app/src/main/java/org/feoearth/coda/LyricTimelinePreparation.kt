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
            // Two voices can start together and sing the same text with distinct timing.
            group.groupBy { Triple(it.text, it.duration, it.syllables) }.values.map { duplicates ->
                val best = duplicates.first()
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
    data class Link(val primary: Int, val secondary: Int) {
        fun offset(primary: List<LyricLine>, secondary: List<LyricLine>) =
            primary[this.primary].time - secondary[this.secondary].time
    }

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

    fun exact(
        primary: List<LyricLine>, secondary: List<LyricLine>, window: Long,
        offset: Long = 0, minKeyLength: Int = 1,
    ): List<Link> {
        val a = keys(primary)
        val b = keys(secondary)
        var next = 0
        return buildList {
            for (i in primary.indices) {
                val key = a[i]
                if (key.length < minKeyLength) continue
                val j = nearest(secondary, primary[i].time - offset, window) { b[it] == key } ?: continue
                if (j < next || nearest(primary, secondary[j].time + offset, window) { a[it] == key } != i) continue
                add(Link(i, j))
                next = j + 1
            }
        }
    }

    private fun nearest(lines: List<LyricLine>, time: Long, window: Long, accept: (Int) -> Boolean): Int? {
        var best: Int? = null
        var distance = Long.MAX_VALUE
        for (i in nearby(lines, time, window)) {
            if (!accept(i)) continue
            val delta = abs(lines[i].time - time)
            if (delta < distance) {
                distance = delta
                best = i
            } else if (delta == distance) best = null
        }
        return best
    }

    /** Only a single unmatched row on each side of two exact anchors can be a text variant. */
    fun includingVariants(
        primary: List<LyricLine>, secondary: List<LyricLine>, anchors: List<Link>, tolerance: Long,
    ): List<Link> = buildList {
        for ((left, right) in anchors.zipWithNext()) {
            add(left)
            if (right.primary != left.primary + 2 || right.secondary != left.secondary + 2) continue
            val candidate = Link(left.primary + 1, left.secondary + 1)
            val expected = (left.offset(primary, secondary) + right.offset(primary, secondary)) / 2
            if (abs(candidate.offset(primary, secondary) - expected) <= tolerance &&
                minorVariant(LyricTextIdentity.key(primary[candidate.primary].text),
                    LyricTextIdentity.key(secondary[candidate.secondary].text))) add(candidate)
        }
        anchors.lastOrNull()?.let(::add)
    }

    private fun minorVariant(a: String, b: String): Boolean {
        val shorter = minOf(a.length, b.length)
        if (shorter < 6) return false
        val allowed = if (shorter >= 10) 2 else 1
        if (abs(a.length - b.length) > allowed) return false
        val prefix = a.commonPrefixWith(b).length
        val suffix = a.substring(prefix).commonSuffixWith(b.substring(prefix)).length
        return maxOf(a.length, b.length) - prefix - suffix <= allowed
    }

    private fun sungEnd(line: LyricLine): Long? {
        val words = line.syllables.takeIf { line.hasPlayableWordTiming }
        return words?.filter { it.spokenUnits > 0 }?.maxOfOrNull { it.time + it.duration }
            ?: line.duration?.takeIf { it > 0 }?.let { line.time + it }
    }

    /** Only add an unpaired line when it lies in an unoccupied interval. */
    fun fitsGap(line: LyricLine, offset: Long, previous: LyricLine?, following: LyricLine?): Boolean {
        val time = line.time + offset
        if (time < 0) return false
        if (previous != null) {
            val end = sungEnd(previous) ?: return false
            if (time <= previous.time || time < end) return false
        }
        if (following != null && time >= following.time) return false
        val end = sungEnd(line)
        if (end != null) return following == null || end + offset <= following.time
        val key = LyricTextIdentity.key(line.text)
        return listOfNotNull(previous, following).none { neighbor ->
            if (abs(neighbor.time - time) >= 900) return@none false
            val other = LyricTextIdentity.key(neighbor.text)
            key.isNotEmpty() && (key == other || minorVariant(key, other))
        }
    }

    private data class Span(val start: Int, val end: Int, val word: LyricSyllable)

    private fun spans(words: List<LyricSyllable>, trim: Int): List<Span> {
        var index = -trim
        return words.map { token ->
            val end = index + token.text.length
            Span(index, end, token).also { index = end }
        }
    }

    fun borrowTiming(owner: LyricLine, donor: LyricLine, offset: Long): List<LyricSyllable> {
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

    fun mergeProviderRows(base: List<LyricLine>, timed: List<LyricLine>, duration: Long): List<LyricLine> {
        if (base.isEmpty()) return timed
        if (timed.isEmpty()) return base
        val anchors = exact(timed, base, 4_000)
        if (anchors.isEmpty() || anchors.size * 2 < minOf(base.size, timed.size)) {
            val timedQuality = LyricQuality.evaluate(LyricDocument(timed), duration)
            val baseQuality = LyricQuality.evaluate(LyricDocument(base), duration)
            return if (timedQuality.score >= baseQuality.score) timed else base
        }
        val matches = includingVariants(timed, base, anchors, 900)
        val merged = timed.toMutableList()
        for (link in matches) {
            val line = timed[link.primary]
            val alternate = base[link.secondary]
            if (!line.hasPlayableWordTiming && alternate.hasPlayableWordTiming &&
                abs(link.offset(timed, base)) <= 350) {
                // Both provider formats already use the same recording's media clock.
                val words = borrowTiming(line, alternate, 0)
                merged[link.primary] = line.copy(syllables = words)
            }
        }
        val first = matches.first()
        if (first.primary == 0 && abs(first.offset(timed, base)) <= 900) {
            merged += base.take(first.secondary).filter { fitsGap(it, 0, null, timed.first()) }
        }
        for ((left, right) in matches.zipWithNext()) {
            if (right.primary != left.primary + 1 || abs(left.offset(timed, base) - right.offset(timed, base)) > 900) continue
            merged += base.subList(left.secondary + 1, right.secondary).filter {
                fitsGap(it, 0, timed[left.primary], timed[right.primary])
            }
        }
        val last = matches.last()
        if (last.primary == timed.lastIndex && abs(last.offset(timed, base)) <= 900) {
            merged += base.drop(last.secondary + 1).filter { fitsGap(it, 0, timed.last(), null) }
        }
        return merged.sortedBy(LyricLine::time)
    }

    fun annotations(
        primary: List<LyricLine>, original: List<LyricLine>, secondary: List<LyricLine>, tolerance: Long,
        requireSameText: Boolean = false,
    ): Map<Int, String> {
        if (primary.isEmpty() || secondary.isEmpty()) return emptyMap()
        fun direct(rows: List<LyricLine>, annotations: List<LyricLine>, window: Long): Map<Int, String> = buildMap {
            for (line in annotations) {
                val index = nearest(rows, line.time, window) { true } ?: continue
                if (line.text != rows[index].text && line.text != "//") putIfAbsent(index, line.text)
            }
        }
        if (original.isEmpty()) return direct(primary, secondary, tolerance)
        val values = direct(original, secondary, tolerance)
        val anchors = exact(primary, original, 4_000)
        val links = if (requireSameText) anchors else includingVariants(primary, original, anchors, 900)
        val canonical = links.mapNotNull { link -> values[link.secondary]?.let { link.primary to it } }.toMap()
        // Some providers supply annotations at the authored onset even when
        // the corresponding line is absent from their independently edited LRC.
        val unreferenced = secondary.filter { nearby(original, it.time, tolerance).isEmpty() }
        return direct(primary, unreferenced, minOf(tolerance, 180)) + canonical
    }
}

// SPDX-License-Identifier: GPL-3.0-only
// Timing adapted from Coda's TimedLyricTextBuilder, LyricHighlightRevealProgress and LyricLongToneEmphasis.
// See ThirdPartyNotices/MeloX.md.
package org.feoearth.coda

import java.text.BreakIterator
import java.util.Locale

internal data class KaraokeGlyphPhase(val reveal: Float, val lift: Float, val emphasis: Float, val glow: Float) {
    companion object {
        val Unstarted = KaraokeGlyphPhase(0f, 0f, 0f, 0f)
        val Settled = KaraokeGlyphPhase(1f, 1f, 0f, 0f)
        val Sharp = KaraokeGlyphPhase(1f, 0f, 0f, 0f)
    }
}

/** Absolute seconds and the UTF-16 range of a single extended grapheme in the displayed line. */
internal class KaraokeGlyphTiming(
    val start: Int, val end: Int, val startsAt: Double, val endsAt: Double,
    val whitespace: Boolean, toneStart: Double, toneEnd: Double, toneIndex: Int, toneCount: Int,
    private val wordTimed: Boolean = true,
) {
    private val duration = endsAt - startsAt
    private val toneDuration = toneEnd - toneStart
    private val isLong = !whitespace && toneDuration >= .95
    private val expansion = emphasisAmount(.7, 1.0)
    private val glow = emphasisAmount(.32, .70)
    private val emphasisStart = toneStart + if (toneCount > 1) toneDuration * .55 * toneIndex / (toneCount - 1) else 0.0
    private val emphasisDuration = maxOf(toneDuration, 1.0)
    val beginsAt = if (isLong) minOf(startsAt, emphasisStart) else startsAt
    val settledAt = if (!wordTimed) startsAt else if (isLong) maxOf(endsAt + .55, emphasisStart + emphasisDuration) else endsAt + .55

    fun phase(time: Double, reduced: Boolean): KaraokeGlyphPhase {
        if (!wordTimed) return if (time >= startsAt) KaraokeGlyphPhase.Sharp else KaraokeGlyphPhase.Unstarted
        if (time < startsAt && (!isLong || time < emphasisStart || reduced)) return KaraokeGlyphPhase.Unstarted
        if (whitespace) return if (time >= startsAt) KaraokeGlyphPhase.Sharp else KaraokeGlyphPhase.Unstarted
        if (time >= settledAt) return if (reduced) KaraokeGlyphPhase.Sharp else KaraokeGlyphPhase.Settled
        val elapsed = (time - startsAt).coerceAtLeast(0.0)
        val raw = when {
            time < startsAt -> 0.0
            time >= endsAt -> 1.0
            else -> (elapsed / duration).unit()
        }
        val reveal = if (isLong && duration > .3 + .16) {
            (.82 * smootherStep(elapsed / .3) + .08 * raw + .10 * smootherStep((time - (endsAt - .16)) / .16)).unit()
        } else smootherStep(raw)
        if (reduced) return KaraokeGlyphPhase(reveal.toFloat(), 0f, 0f, 0f)
        val progress = (elapsed / maxOf(.001, duration + .32)).unit()
        val lift = progress * progress * (3 - 2 * progress)
        val envelopeProgress = ((time - emphasisStart) / emphasisDuration).unit()
        val envelope = if (!isLong) 0.0 else if (envelopeProgress <= .5) {
            smootherStep(envelopeProgress / .5)
        } else 1 - smootherStep((envelopeProgress - .5) / .5)
        val attack = (elapsed / .12).unit()
        val tail = (1 - (time - endsAt) / .55).unit()
        return KaraokeGlyphPhase(
            reveal.toFloat(), lift.toFloat(), (envelope * expansion).toFloat(),
            maxOf(envelope * glow, attack * tail * .48).toFloat(),
        )
    }

    private fun emphasisAmount(minimum: Double, maximum: Double): Double =
        minimum + (maximum - minimum) * smootherStep((toneDuration - .95) / (2.8 - .95))
}

internal object KaraokeTiming {
    private val grapheme = Regex("\\X")

    private data class CharacterTiming(
        val text: String, val offset: Int, val start: Double, val end: Double,
        val syllableStart: Double, val syllableEnd: Double, val index: Int, val count: Int, val wordTimed: Boolean,
    ) {
        val whitespace: Boolean get() = text.all(Char::isWhitespace)
        val latin: Boolean get() = text.all { it in 'a'..'z' || it in 'A'..'Z' }
    }

    fun glyphs(line: LyricLine): List<KaraokeGlyphTiming> {
        if (!line.hasPlayableWordTiming) return emptyList()
        val source = line.syllables.joinToString("") { it.text }
        val leading = when {
            source == line.text -> 0
            source.trim() == line.text -> source.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            else -> return emptyList()
        }
        var offset = 0
        val characters = line.syllables.flatMap { syllable ->
            val clusters = grapheme.findAll(syllable.text).toList()
            val startTime = (if (syllable.wordTimed) syllable.time else line.time) / 1000.0
            val duration = if (syllable.wordTimed) syllable.duration.coerceAtLeast(0) / 1000.0 else 0.0
            val endTime = startTime + duration
            clusters.mapIndexed { index, cluster ->
                val start = startTime + duration * index / clusters.size
                val end = if (index == clusters.lastIndex) endTime else startTime + duration * (index + 1) / clusters.size
                CharacterTiming(cluster.value, offset, start, end, startTime, endTime, index, clusters.size, syllable.wordTimed)
                    .also { offset += cluster.value.length }
            }
        }

        val words = BreakIterator.getWordInstance(Locale.ROOT)
        val result = ArrayList<KaraokeGlyphTiming>(characters.size)
        // The native word tokenizer is used on each non-whitespace phrase, as in Coda.
        var nextCharacter = 0
        for (phrase in phrases.findAll(source)) {
            val range = phrase.range.first..phrase.range.last
            words.setText(phrase.value)
            val tokenStarts = mutableListOf<Int>()
            var start = words.first()
            var end = words.next()
            while (end != BreakIterator.DONE) {
                if ((start until end).any { phrase.value[it].isLetterOrDigit() }) tokenStarts += range.first + start
                start = end
                end = words.next()
            }
            // Leading punctuation joins the first token, and inter-token punctuation joins the prior one.
            val boundaries = listOf(range.first) + tokenStarts.drop(1) + (range.last + 1)
            for ((from, to) in boundaries.zipWithNext()) {
                while (nextCharacter < characters.size && characters[nextCharacter].offset < from) nextCharacter++
                val firstCharacter = nextCharacter
                while (nextCharacter < characters.size && characters[nextCharacter].offset < to) nextCharacter++
                val glyphs = characters.subList(firstCharacter, nextCharacter)
                val isLatinWord = glyphs.size > 1 && glyphs.all { it.latin && it.wordTimed }
                val first = glyphs.minOfOrNull { it.start } ?: continue
                val last = glyphs.maxOf { it.end }
                glyphs.forEachIndexed { index, character ->
                    val textStart = character.offset - leading
                    val textEnd = textStart + character.text.length
                    if (character.whitespace || textStart < 0 || textEnd > line.text.length) return@forEachIndexed
                    result += KaraokeGlyphTiming(
                        textStart, textEnd, character.start, character.end, false,
                        if (isLatinWord) first else character.syllableStart,
                        if (line.isInterlude) character.syllableStart else if (isLatinWord) last else character.syllableEnd,
                        if (isLatinWord) index else character.index,
                        if (isLatinWord) glyphs.size else character.count, character.wordTimed,
                    )
                }
            }
        }
        return result
    }

    private val phrases = Regex("""[^\s\p{Z}]+""")
}

private fun Double.unit() = coerceIn(0.0, 1.0)

private fun smootherStep(value: Double): Double {
    val p = value.unit()
    return p * p * p * (p * (p * 6 - 15) + 10)
}

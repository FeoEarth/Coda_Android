// SPDX-License-Identifier: GPL-3.0-only
// Timeline and clock adapted from Coda's LyricsCursor, LyricPlaybackTimeline and LyricPlaybackClock.
// See ThirdPartyNotices/MeloX.md.
package org.feoearth.coda

import java.util.TreeMap
import java.util.TreeSet
import kotlin.math.abs

internal data class LyricPlaybackClock(
    val revision: Int = 0,
    val rate: Double = 0.0,
    private val anchor: Double = 0.0,
    private val sampledAt: Long = 0L,
    private val duration: Double = 0.0,
) {
    fun position(atNanos: Long): Double {
        val projected = anchor + elapsed(atNanos) * rate
        return if (duration > 0) projected.coerceAtMost(duration) else projected
    }

    fun resample(
        position: Double, rate: Double, duration: Double, atNanos: Long, discontinuity: Boolean,
    ): LyricPlaybackClock {
        if (!position.isFinite()) return this
        val nextRate = rate.takeIf { it.isFinite() && it > 0 } ?: 0.0
        val projected = this.position(atNanos)
        val drift = position - projected
        // Slew the small reporting jitter. A real seek (even a short one) must replace the anchor.
        val corrected = if (!discontinuity && nextRate > 0 && this.rate > 0 && abs(drift) < .12) {
            projected + maxOf(drift * .08, -elapsed(atNanos) * this.rate * .5)
        } else position
        return LyricPlaybackClock(
            if (discontinuity) revision + 1 else revision, nextRate, corrected.coerceAtLeast(0.0),
            atNanos, duration.takeIf(Double::isFinite) ?: 0.0,
        )
    }

    private fun elapsed(atNanos: Long): Double = (atNanos - sampledAt).coerceAtLeast(0) / 1e9
}

internal data class LyricPlaybackPosition(
    val focus: Int = -1,
    val active: Set<Int> = emptySet(),
    val nextTransition: Double? = null,
)

/** Precompute the line-change boundaries. A display frame only searches the resulting timeline. */
internal class LyricPlaybackTimeline(private val lines: List<LyricLine>) {
    private class Boundary {
        val entering = mutableListOf<Int>()
        val leaving = mutableListOf<Int>()
    }

    val advance = if (lines.any { !it.isInterlude && it.hasPlayableWordTiming }) 0.0 else .2
    private val starts = DoubleArray(lines.size) { lines[it].time / 1000.0 }
    private val ends = lines.mapIndexed { index, line ->
        line.duration?.takeIf { it > 0 }?.let { (line.time.toDouble() + it) / 1000.0 }
    }
    private val times: DoubleArray
    private val positions: List<LyricPlaybackPosition>

    init {
        val boundaries = TreeMap<Double, Boundary>()
        for (index in lines.indices) {
            boundaries.getOrPut(starts[index], ::Boundary).entering.add(index)
            ends[index]?.let { boundaries.getOrPut(it, ::Boundary).leaving.add(index) }
        }
        times = boundaries.keys.toDoubleArray()
        val active = TreeSet<Int>()
        var latest = -1
        positions = boundaries.values.mapIndexed { step, boundary ->
            for (index in boundary.leaving) active.remove(index)
            for (index in boundary.entering) {
                latest = index
                if (ends[index] != null) active.add(index)
            }
            val selection = when {
                ends[latest] == null || active.isEmpty() -> active + latest
                else -> active.toSet()
            }
            LyricPlaybackPosition(selection.maxOrNull() ?: latest, selection, times.getOrNull(step + 1))
        }
    }

    fun position(time: Double): LyricPlaybackPosition {
        val boundary = times.binarySearch(time + advance)
        val index = if (boundary >= 0) boundary else -boundary - 2
        return positions.getOrElse(index) { LyricPlaybackPosition(nextTransition = times.firstOrNull()) }
    }

    fun timeUntilFollowingLine(index: Int, time: Double, rate: Double): Double? =
        starts.getOrNull(index + 1)?.takeIf { rate > 0 }?.let { (it - time - advance) / rate }

    fun timedWordGap(previous: Int, target: Int): Double? {
        val end = ends.getOrNull(previous) ?: return null
        if (ends.getOrNull(target) == null ||
            !lines[previous].hasPlayableWordTiming || !lines[target].hasPlayableWordTiming || lines[previous].isInterlude || lines[target].isInterlude) return null
        return starts[target] - end
    }
}

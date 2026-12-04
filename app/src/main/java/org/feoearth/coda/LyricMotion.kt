// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from the iOS spring and focus movement in Coda's AppleMusicLyricsColumn.
// See ThirdPartyNotices/MeloX.md.
package org.feoearth.coda

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

internal const val LyricFocusAnchor = .36f

internal data class LyricRowAppearance(val alpha: Float, val blur: Float, val scale: Float) {
    companion object {
        fun resolve(distance: Int, active: Boolean, browsing: Boolean, seek: Boolean, sharp: Boolean): LyricRowAppearance {
            val selected = active || seek
            val alpha = when {
                selected -> 1f
                browsing || sharp -> .72f
                distance < 0 -> .30f
                else -> maxOf(.30f, .58f - abs(distance) * .055f)
            }
            val blur = if (selected || browsing || sharp) 0f else minOf(3.5f, abs(distance) * .65f)
            return LyricRowAppearance(alpha, blur, if (selected || browsing) 1f else .98f)
        }
    }
}

internal class LyricFollowSpring private constructor(frequency: Double, dampingRatio: Double) {
    private val attenuation = frequency * dampingRatio
    private val oscillation = frequency * sqrt(1 - dampingRatio * dampingRatio)
    val duration = ln(hypot(1.0, attenuation / oscillation) / .005) / attenuation

    fun progress(fraction: Double): Float {
        if (fraction >= 1) return 1f
        val time = fraction.coerceAtLeast(0.0) * duration
        val remaining = exp(-attenuation * time) * (cos(oscillation * time) + attenuation / oscillation * sin(oscillation * time))
        return (1 - remaining).toFloat()
    }

    companion object {
        val LineChange = LyricFollowSpring(frequency = 10.0, dampingRatio = .9)

        fun timedWord(gap: Double): LyricFollowSpring {
            val progress = ((gap - .20) / .55).coerceIn(0.0, 1.0)
            val period = .48 + progress * .27
            return LyricFollowSpring(frequency = 2 * PI / period, dampingRatio = .90 - progress * .12)
        }
    }
}

internal class LyricCascade(
    val distance: Float,
    orderedRows: List<Int>,
    val spring: LyricFollowSpring,
    remaining: Double?,
    carriedOffset: (Int) -> Float,
) {
    private data class Row(val initialOffset: Float, val lag: Float)

    private val delayStep = if (distance < 0) .025 else .05
    private val rows = orderedRows.mapIndexed { order, index ->
        val delay = (order - 1).coerceAtLeast(0) * delayStep
        index to Row(carriedOffset(index), (delay / spring.duration).coerceAtMost(.8).toFloat())
    }.toMap()
    private val fullDuration = spring.duration + (orderedRows.size - 2).coerceAtLeast(0) * delayStep
    val duration = minOf(fullDuration, remaining?.times(.8) ?: fullDuration)

    fun offset(index: Int, progress: Float): Float {
        val row = rows[index] ?: return 0f
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0) return row.initialOffset
        if (p >= 1) return 0f
        val rowProgress = p * p / (p + row.lag * (1 - p))
        return distance * (p - rowProgress) + row.initialOffset * (1 - rowProgress)
    }
}

internal class LyricScrollVisibility {
    private var distance = 0f
    private var visible = true

    fun begin(interfaceVisible: Boolean) {
        distance = 0f
        visible = interfaceVisible
    }

    fun update(offsetDelta: Float, hideThreshold: Float): Boolean? {
        if (!offsetDelta.isFinite() || !hideThreshold.isFinite()) return null
        if (offsetDelta < 0) {
            distance = 0f
            if (visible) return null
            visible = true
            return true
        }
        if (offsetDelta <= 0 || !visible) return null
        distance += offsetDelta
        if (distance < hideThreshold.coerceAtLeast(1f)) return null
        distance = 0f
        visible = false
        return false
    }
}

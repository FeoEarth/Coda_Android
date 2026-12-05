// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.cos

@Composable
internal fun rememberAccountCardFlow(visible: Boolean): State<Double> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reduced = rememberPlayerReduceMotion()
    val power = rememberFluidPower()
    val clock = remember { mutableDoubleStateOf(-1.0) }
    LaunchedEffect(lifecycle, visible, reduced, power) {
        if (reduced || power.lowPower || power.overheated) clock.doubleValue = -1.0
        if (!visible || reduced || power.lowPower || power.overheated) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var last = 0L
            while (true) withFrameNanos { now ->
                if (last == 0L || now - last >= 41_666_667L) {
                    if (last == 0L) {
                        if (clock.doubleValue < 0.0) clock.doubleValue = now / 1e9
                    } else {
                        clock.doubleValue += (now - last) / 1e9
                    }
                    last = now
                }
            }
        }
    }
    return clock
}

private data class AccountCloud(val color: Int, val opacity: Float, val w: Float, val h: Float, val blur: Float,
    val x: Float, val y: Float, val angle: Float, val dx: Float, val dy: Float, val swing: Float,
    val periodX: Double, val periodY: Double, val periodZ: Double)

private val clouds = listOf(
    AccountCloud(0, 1f, 1.1f, .26f, 26f, -.22f, -.24f, 28f, 52f, 34f, 16f, 7.5, 6.1, 9.7),
    AccountCloud(3, .9f, .8f, .3f, 24f, -.25f, -.02f, -18f, 64f, 40f, 20f, 8.3, 6.7, 10.9),
    AccountCloud(2, 1f, .5f, .11f, 16f, .16f, -.06f, -14f, 58f, 46f, 28f, 6.7, 7.9, 8.9),
    AccountCloud(0, .85f, .95f, .12f, 24f, .02f, .17f, -24f, 60f, 38f, 18f, 9.1, 7.1, 10.1),
)

internal fun Modifier.accountCardBackground(provider: MusicProvider, enabled: Boolean, clock: State<Double>): Modifier =
    drawWithCache {
        val palette = Palette.getValue(provider)
        val start = if (enabled) palette[1] else muted(palette[1])
        val end = if (enabled) palette[3] else muted(palette[2])
        val backing = Brush.verticalGradient(listOf(start, end))
        val shade = Brush.verticalGradient(.5f to palette[0].copy(alpha = 0f), 1f to palette[2].copy(alpha = .55f))
        val scale = maxOf(size.width / 250f, size.height / 334f)
        val brushes = if (enabled) clouds.map { cloud ->
            val color = palette[cloud.color]
            Brush.radialGradient(colorStops = arrayOf(0f to color.copy(alpha = cloud.opacity),
                .45f to color.copy(alpha = cloud.opacity * .7f), 1f to color.copy(alpha = 0f)),
                center = Offset.Zero, radius = 1f)
        } else emptyList()
        onDrawBehind {
            drawRect(backing)
            if (enabled) {
                val time = clock.value
                fun swing(amount: Float, period: Double, shift: Double): Float =
                    if (time < 0) 0f else -amount * cos(PI * ((time + provider.ordinal * 7.4 + shift) % (period * 2)) / period).toFloat()
                for ((i, cloud) in clouds.withIndex()) {
                    val center = Offset(size.width / 2 + scale * (250f * cloud.x + swing(cloud.dx, cloud.periodX, i * 2.3)),
                        size.height / 2 + scale * (334f * cloud.y + swing(cloud.dy, cloud.periodY, i * 3.91)))
                    withTransform({
                        translate(center.x, center.y)
                        rotate(cloud.angle + swing(cloud.swing, cloud.periodZ, i * 1.38), Offset.Zero)
                        scale((125f * cloud.w + cloud.blur * 3) * scale, (167f * cloud.h + cloud.blur * 3) * scale, Offset.Zero)
                    }) { drawRect(brushes[i], Offset(-1f, -1f), Size(2f, 2f)) }
                }
                drawRect(shade)
            }
        }
    }

private fun muted(color: Color): Color {
    val gray = color.red * .299f + color.green * .587f + color.blue * .114f
    return Color((gray + (color.red - gray) * .22f) * .82f, (gray + (color.green - gray) * .22f) * .82f,
        (gray + (color.blue - gray) * .22f) * .82f)
}

private val Palette = mapOf(
    MusicProvider.Netease to listOf(Color(0xFFFF2600), Color(0xFFFF8A7A), Color(0xFFD4142A), Color(0xFFFFB3AE)),
    MusicProvider.QQ to listOf(Color(0xFF12B86E), Color(0xFFF5CC1B), Color(0xFF0B8F72), Color(0xFF8ED65A)),
    MusicProvider.Kugou to listOf(Color(0xFF0062FF), Color(0xFF5FB2FF), Color(0xFF0040C2), Color(0xFF8FB4FF)),
    MusicProvider.Qishui to listOf(Color(0xFF18A83A), Color(0xFF9AD03A), Color(0xFF0B2A1C), Color(0xFF22B3A0)),
    MusicProvider.Bodian to listOf(Color(0xFF05C995), Color(0xFF3FD9B4), Color(0xFF067A63), Color(0xFF7FE3C6)),
)

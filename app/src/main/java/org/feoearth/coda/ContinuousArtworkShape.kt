package org.feoearth.coda

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/** A continuous curve from the flat edge through each square corner. */
internal data class ContinuousArtworkShape(val radius: Dp, val usesFullRadius: Boolean = false) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline.Generic {
        val half = size.minDimension / 2f
        val corner = with(density) { radius.toPx() }.coerceIn(0f, if (usesFullRadius) half else half / 1.5f)
        val reach = minOf(1.5f, half / corner.coerceAtLeast(.001f))
        val path = Path()
        fun curve(originX: Float, originY: Float, dx: Float, dy: Float, swap: Boolean) {
            fun x(a: Float, b: Float) = originX + dx * (if (swap) b else a) * corner
            fun y(a: Float, b: Float) = originY + dy * (if (swap) a else b) * corner
            path.lineTo(x(reach, 0f), y(reach, 0f))
            path.cubicTo(x(.85f, 0f), y(.85f, 0f), x(.68f, 0f), y(.68f, 0f), x(.42f, .11f), y(.42f, .11f))
            path.cubicTo(x(.26f, .18f), y(.26f, .18f), x(.18f, .26f), y(.18f, .26f), x(.11f, .42f), y(.11f, .42f))
            path.cubicTo(x(0f, .68f), y(0f, .68f), x(0f, .85f), y(0f, .85f), x(0f, reach), y(0f, reach))
        }
        path.moveTo(corner * reach, 0f)
        curve(size.width, 0f, -1f, 1f, false)
        curve(size.width, size.height, -1f, -1f, true)
        curve(0f, size.height, 1f, -1f, false)
        curve(0f, 0f, 1f, 1f, true)
        path.close()
        return Outline.Generic(path)
    }
}

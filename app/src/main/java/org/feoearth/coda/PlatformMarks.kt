// SPDX-License-Identifier: AGPL-3.0-or-later
// Geometry from Coda 0.1.5 PlatformMark.swift.
package org.feoearth.coda

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

internal object PlatformMarks {
    private val marks = mapOf(
        MusicProvider.Netease to mark("Netease", outline = "M17.7,2.7 C17.05,2.05,16.6,1.73,15.75,1.73 C14.1,1.73,13.15,3.05,13.63,4.82 L15.2,10.4 C15.4,11.2,15.5,11.7,15.5,12.32 C15.5,14.2,14.03,15.75,12.15,15.75 C10.17,15.75,8.66,14.25,8.66,12.32 C8.66,9.25,11.05,6.95,14.3,6.95 C18.1,6.95,20.9,9.8,20.9,13.45 C20.9,18.15,16.95,21.77,12.1,21.77 C6.9,21.77,2.7,17.65,2.7,12.48 C2.7,8.45,5.1,4.9,8.58,3.68"),
        MusicProvider.QQ to mark("QQ", "M15.94,4.77 C15.41,6.85,13.86,8.52,11.77,9.56 L14.84,14.74 C15.13,15.23,15.26,15.74,15.26,16.32 C15.26,18.12,13.58,19.5,11.49,19.5 C9.49,19.5,8.02,18.21,8.02,16.42 C8.02,14.62,9.59,13.24,11.59,13.24 C11.89,13.24,12.11,13.3,12.48,13.38 L8.77,7.23 C8.41,6.81,8.58,6.3,9.21,6.3 C11.93,6.3,14.06,5.79,15.64,4.56 C15.78,4.44,15.99,4.58,15.94,4.77 Z", ring = true),
        MusicProvider.Kugou to mark("Kugou", "M10,10.73 L13.45,7.27 L15.94,7.27 L11.72,11.59 L15.29,15.99 L15.19,16.13 L12.91,16.13 L9.89,12.46 L9.46,16.13 L7.4,16.13 L8.27,7.27 L10.43,7.27 Z", ring = true),
        MusicProvider.Qishui to mark("Qishui", "M18.91,2.66 L20.14,7.11 L15.97,7.11 L17.9,14.34 L21.3,14.34 L13.78,16.82 L17.86,16.82 C17.4,19.45,14.95,21.34,11.95,21.34 C8.78,21.34,6.04,18.82,6.04,15.94 L2.7,15.94 L10.56,13.46 L6.3,13.46 C7.2,11.06,9.44,9.52,11.88,9.52 L10.06,2.66 Z"),
        MusicProvider.Bodian to mark("Bodian", "M10.3,12.75 L14.75,15.05 C15.2,15.3,15.15,15.85,14.7,16 L10.3,17.6 C9.9,17.75,9.5,17.5,9.5,17.05 L9.5,13.25 C9.5,12.75,9.9,12.5,10.3,12.75 Z", outline = "M10.42,5.19 L10.42,9.05 L15.1,10.18 C17.3,10.8,18.56,12.3,18.56,14.32 L18.56,17.9 C18.56,20.5,16.5,22.1,13.7,21.7 L8.06,20.46 C6.4,19.98,5.44,18.44,5.44,16.48 L5.44,5.19 C5.44,3.3,6.35,2.2,7.9,2.2 C9.35,2.2,10.42,3.45,10.42,5.19 Z"),
    )

    operator fun get(provider: MusicProvider): ImageVector = marks.getValue(provider)

    private fun mark(name: String, fill: String? = null, outline: String? = null, ring: Boolean = false): ImageVector {
        val ink = SolidColor(Color.Black)
        return ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (fill != null) addPath(PathParser().parsePathString(fill).toNodes(), fill = ink)
            if (outline != null) addPath(PathParser().parsePathString(outline).toNodes(), stroke = ink,
                strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            if (ring) addPath(PathParser().parsePathString("M12,2.4A9.6,9.6 0 1 1 12,21.6A9.6,9.6 0 1 1 12,2.4Z").toNodes(),
                stroke = ink, strokeLineWidth = 1.8f)
        }.build()
    }
}

package org.feoearth.coda

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class NowPlayingLayout {
    Portrait, Landscape, TabletPortrait, TabletLandscape;

    val showsSidePanel: Boolean get() = this == Landscape || this == TabletLandscape

    companion object {
        fun forWindow(width: Dp, height: Dp): NowPlayingLayout = when {
            width >= 600.dp && height > width -> TabletPortrait
            width >= 600.dp && height >= 480.dp -> TabletLandscape
            width >= 560.dp && width > height -> Landscape
            else -> Portrait
        }
    }
}

internal data class TabletPlayerColumns(val playbackWidth: Dp, val controlsWidth: Dp, val trailingInset: Dp)

internal fun tabletPlayerColumns(width: Dp): TabletPlayerColumns {
    // The leading edge of the centered 44 dp handle is the panel divider.
    val playbackWidth = ((width - 44.dp) / 2).coerceAtLeast(0.dp)
    val preferredInset = (width * .05f).coerceIn(24.dp, 72.dp)
    val inset = minOf(preferredInset, ((playbackWidth - 248.dp) / 2).coerceAtLeast(0.dp))
    return TabletPlayerColumns(playbackWidth, minOf(520.dp, playbackWidth - inset * 2), preferredInset)
}

internal fun tabletPortraitPlayerWidth(width: Dp): Dp {
    val inset = minOf(72.dp, width * .06f)
    return (width - inset * 2).coerceIn(0.dp, 960.dp)
}

@Immutable
internal data class LyricControlsInsets(val visible: Dp = 0.dp, val expanded: Dp = 0.dp)

internal fun lyricViewportPadding(height: Dp, controls: LyricControlsInsets): PaddingValues {
    val visibleHeight = (height - controls.visible).coerceAtLeast(0.dp)
    val expandedHeight = (height - controls.expanded).coerceAtLeast(0.dp)
    // Use the same reading position with the controls shown or hidden. A short
    // window brings it up enough to keep wrapped lines clear of the controls.
    val focus = minOf(height * LyricFocusAnchor, expandedHeight * .52f, visibleHeight)
    return PaddingValues(top = focus, bottom = visibleHeight - focus)
}

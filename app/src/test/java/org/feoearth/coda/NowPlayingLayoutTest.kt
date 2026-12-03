package org.feoearth.coda

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingLayoutTest {
    @Test
    fun tabletPlayerAdaptsToRotationAndNarrowWindows() {
        assertEquals(NowPlayingLayout.TabletLandscape, NowPlayingLayout.forWindow(1024.dp, 768.dp))
        assertEquals(NowPlayingLayout.TabletPortrait, NowPlayingLayout.forWindow(768.dp, 1024.dp))
        assertEquals(NowPlayingLayout.Portrait, NowPlayingLayout.forWindow(520.dp, 1024.dp))
        assertEquals(NowPlayingLayout.Landscape, NowPlayingLayout.forWindow(840.dp, 390.dp))
    }

    @Test
    fun splitControlsFitAndLyricsStartAtTheLeadingEdgeOfTheHandle() {
        val normal = tabletPlayerColumns(1024.dp)
        val narrow = tabletPlayerColumns(600.dp)

        assertEquals(490.dp, normal.playbackWidth)
        assertEquals(387.6f, normal.controlsWidth.value, .01f)
        assertTrue(narrow.controlsWidth >= 248.dp)
        assertTrue(narrow.controlsWidth <= narrow.playbackWidth)
    }

    @Test
    fun portraitLyricsUseTheSameWideColumnAsPlaybackControls() {
        assertEquals(675.84f, tabletPortraitPlayerWidth(768.dp).value, .01f)
        assertEquals(960.dp, tabletPortraitPlayerWidth(1280.dp))
    }

    @Test
    fun hidingControlsRevealsMoreRowsWithoutMovingTheReadingPosition() {
        val visible = lyricViewportPadding(700.dp, LyricControlsInsets(210.dp, 210.dp))
        val hidden = lyricViewportPadding(700.dp, LyricControlsInsets(0.dp, 210.dp))

        assertEquals(252f, visible.calculateTopPadding().value, .01f)
        assertEquals(visible.calculateTopPadding(), hidden.calculateTopPadding())
        assertEquals(210f, (hidden.calculateBottomPadding() - visible.calculateBottomPadding()).value, .01f)
    }

    @Test
    fun shortWindowsLeaveRoomForWrappedLyricsAboveControls() {
        val visible = lyricViewportPadding(420.dp, LyricControlsInsets(224.dp, 224.dp))
        val hidden = lyricViewportPadding(420.dp, LyricControlsInsets(0.dp, 224.dp))

        assertEquals(visible.calculateTopPadding(), hidden.calculateTopPadding())
        assertTrue(visible.calculateTopPadding() < 110.dp)
        assertTrue(visible.calculateBottomPadding() >= 90.dp)
    }
}

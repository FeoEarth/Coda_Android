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

    @Test
    fun phoneLandscapeUsesTheSafeAreaHeightToSizeBothColumns() {
        val short = PhoneLandscapePlayerPlan(780.dp, 360.dp)
        val tall = PhoneLandscapePlayerPlan(780.dp, 430.dp)
        assertEquals(29.dp, PhoneLandscapePlayerPlan.ContentTop)
        assertEquals(360.dp, short.leftWidth)
        assertEquals(323.dp, short.contentHeight)
        assertEquals(261.dp, short.coverSize)
        assertEquals(49.5.dp, short.trailingInset)
        assertEquals(370.5.dp, short.panelWidth)
        assertEquals(201.6f, short.overlayHeight.value, .01f)
        assertTrue(tall.coverSize > short.coverSize)
        assertTrue(tall.panelWidth > short.panelWidth)
        assertEquals(780.dp, tall.leftWidth + tall.panelWidth + tall.trailingInset)
    }

    @Test
    fun songMetadataAlignsToTheLandscapeUtilityBarAndWideControlsAreCapped() {
        val plan = PhoneLandscapePlayerPlan(980.dp, 430.dp)
        val trackCenter = plan.contentHeight - plan.metadataHeight / 2 - plan.metadataBottom
        val utilityCenter = plan.contentHeight - plan.utilityHeight / 2
        assertEquals(utilityCenter.value, trackCenter.value, .01f)
        assertEquals(420.dp, plan.controlsWidth)
        assertEquals(plan.overlayHeight.value, (plan.progressHeight + plan.progressGap + plan.transportHeight +
            plan.transportGap + plan.volumeHeight + plan.utilityGap + plan.utilityHeight).value, .01f)
    }

    @Test
    fun phoneLandscapeRetainsTheFullHeightLyricAnchorWhileTheControlsMove() {
        val plan = PhoneLandscapePlayerPlan(800.dp, 390.dp)
        val shown = lyricViewportPadding(plan.contentHeight, LyricControlsInsets(plan.overlayHeight, plan.overlayHeight, fullHeightAnchor = true))
        val hidden = lyricViewportPadding(plan.contentHeight, LyricControlsInsets(0.dp, plan.overlayHeight, fullHeightAnchor = true))
        assertEquals(plan.contentHeight.value * .36f, shown.calculateTopPadding().value, .01f)
        assertEquals(shown.calculateTopPadding(), hidden.calculateTopPadding())
        assertTrue(hidden.calculateBottomPadding() > shown.calculateBottomPadding())
    }
}

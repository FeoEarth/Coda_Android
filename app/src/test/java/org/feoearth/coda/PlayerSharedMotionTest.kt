package org.feoearth.coda

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSharedMotionTest {
    @Test
    fun anInFlightAxisCanSeekBackWithoutSwappingItsEndpoints() {
        val opening = listOf(.17f, .44f, .62f, .51f, .26f)
        val closing = opening.map { playerSeekFraction(fromOpen = true, open = it) }
        assertEquals(opening, opening.map { playerSeekFraction(fromOpen = false, open = it) })
        for ((open, fraction) in opening.zip(closing)) assertEquals(open, 1f - fraction, .000001f)
    }

    @Test
    fun aCommittedCloseHasOneLateDipAndLandsExactly() {
        val spring = PlayerSettle(PlayerSharedFrame(.7f), open = false, velocity = -1.2f, landing = 22f)
        val samples = (0..100).map { spring.frame(spring.durationNanos * it / 100) }
        assertEquals(PlayerSharedFrame(.7f), samples.first())
        assertEquals(PlayerSharedFrame(0f), samples.last())
        assertTrue(samples.zipWithNext().all { (previous, next) -> previous.open >= next.open })
        assertTrue(samples.take(63).all { it.sink == 0f })
        val peak = samples.indices.maxBy { samples[it].sink }
        assertTrue(peak in 79..83)
        assertTrue(samples[peak].sink in 21.9f..22f)
        assertTrue(samples.drop(peak).zipWithNext().all { (previous, next) -> previous.sink >= next.sink })
    }

    @Test
    fun reopeningFromTheDipStartsAtTheRenderedFrame() {
        val close = PlayerSettle(PlayerSharedFrame(1f), open = false, velocity = 0f, landing = 22f)
        val at = close.durationNanos * 81 / 100
        val interrupted = close.frame(at)
        val reopen = PlayerSettle(interrupted, open = true, velocity = close.velocity(at), landing = 0f)
        assertEquals(interrupted, reopen.frame(0L))
        val next = reopen.frame(8_333_333L)
        assertTrue(next.open > interrupted.open)
        assertTrue(next.sink < interrupted.sink)
        assertEquals(PlayerSharedFrame(1f), reopen.frame(reopen.durationNanos))
    }

    @Test
    fun releaseAndCancellationPreserveTheFingersVelocity() {
        val start = PlayerSharedFrame(.76f)
        val fling = PlayerSettle(start, open = false, velocity = -2f, landing = 22f)
        val slow = PlayerSettle(start, open = false, velocity = 0f, landing = 22f)
        assertTrue(fling.frame(8_333_333L).open < slow.frame(8_333_333L).open)
        val cancelled = PlayerSettle(start, open = true, velocity = -2f, landing = 0f, returningFromPull = true)
        assertTrue(cancelled.frame(8_333_333L).open < start.open)
        assertTrue(cancelled.frame(cancelled.durationNanos / 2).open > start.open)
        assertEquals(PlayerSharedFrame(1f), cancelled.frame(cancelled.durationNanos))
        assertEquals(0f, cancelled.frame(cancelled.durationNanos / 2).sink, 0f)
    }

    @Test
    fun theDockMustBelongToTheCurrentWindowAndDismissalUsesSignedVelocity() {
        val window = IntSize(1280, 800)
        val anchor = PlayerDockAnchor(Rect(240f, 708f, 1260f, 772f), window)
        assertTrue(anchor.fits(window))
        assertFalse(anchor.fits(IntSize(800, 1280)))
        assertTrue(playerDismisses(80f, 700f, 1f))
        assertFalse(playerDismisses(80f, -700f, 1f))
        assertTrue(playerDismisses(111f, 0f, 1f))
    }

    @Test
    fun theFoldedAndUnfoldedWindowSelectTheCorrectCodaPresentation() {
        fun style(width: Int, height: Int, tablet: Boolean, desktop: Boolean = false): PlayerMotionStyle {
            val layout = NowPlayingLayout.forWindow(width.dp, height.dp, tablet)
            return PlayerMotionStyle.forWindow(layout, width.dp, height.dp, desktop)
        }
        assertEquals(PlayerMotionStyle.PhonePortrait, style(390, 844, false))
        assertEquals(PlayerMotionStyle.PhoneLandscape, style(844, 390, false))
        assertEquals(PlayerMotionStyle.Pad, style(820, 1080, true))
        assertEquals(PlayerMotionStyle.Pad, style(1080, 820, true))
        assertEquals(PlayerMotionStyle.Desktop, style(1400, 960, true))
        assertEquals(PlayerMotionStyle.Desktop, style(900, 680, true, desktop = true))
    }

    @Test
    fun desktopClipsTheFixedViewportToTheMeasuredDock() {
        val size = Size(1480f, 960f)
        val dock = Rect(350f, 880f, 1450f, 944f)
        val settled = playerZoomPose(0f, size, dock)
        assertEquals(dock.width, size.width * settled.scale, .001f)
        assertEquals(dock.height, settled.maskHeight * settled.scale, .001f)
        assertEquals(dock.center.x, size.width / 2 + settled.offset.x, .001f)
        assertEquals(dock.center.y, size.height / 2 + settled.offset.y, .001f)
        val expanded = playerZoomPose(1f, size, dock)
        assertEquals(1f, expanded.scale, 0f)
        assertEquals(size.height, expanded.maskHeight, 0f)
    }
}

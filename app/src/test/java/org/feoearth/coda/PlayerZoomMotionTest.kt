package org.feoearth.coda

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerZoomMotionTest {
    @Test
    fun collapsedGeometryMatchesTheMeasuredDockAndIgnoresAnOldWindow() {
        val window = IntSize(1280, 900)
        val bounds = Rect(244f, 816f, 1260f, 880f)
        val anchor = PlayerDockAnchor(bounds, 26.dp, window)
        assertTrue(anchor.isIn(window))
        assertFalse(anchor.isIn(IntSize(900, 1280)))

        val (pose, radius) = PlayerZoomGeometry.collapsed(bounds, window, 26f)
        assertEquals(bounds.center.x, (pose.x + .5f) * window.width, .001f)
        assertEquals(bounds.center.y, (pose.y + .5f) * window.height, .001f)
        assertEquals(bounds.width, pose.scale * window.width, .001f)
        assertEquals(bounds.height, pose.maskHeight * pose.scale * window.height, .001f)
        assertEquals(26f, radius * pose.scale, .001f)
        val phone = PlayerZoomGeometry.collapsed(bounds, window, null)
        assertEquals(bounds.height / 2, phone.radius * phone.pose.scale, .001f)
    }

    @Test
    fun predictiveDismissUsesDistanceAndSignedSpeed() {
        assertFalse(shouldDismissPlayer(80f, 0f, 1f))
        assertTrue(shouldDismissPlayer(80f, 900f, 1f))
        assertFalse(shouldDismissPlayer(80f, -900f, 1f))
        assertTrue(shouldDismissPlayer(111f, 0f, 1f))
        assertFalse(shouldDismissPlayer(111f, 0f, 2f))
    }

    @Test(timeout = 5_000)
    fun cancelledDragPreservesVelocityBeforeReversing() = runBlocking {
        val clock = BroadcastFrameClock()
        val motion = PlayerZoomMotion(initiallyExpanded = true)
        val height = 800f
        motion.drag(70f, height, 1f, reduced = false)
        motion.release(70f, 1000f, height, 1f, dismiss = false, PlayerZoomGeometry())
        val animation = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            motion.animateGeometry(true, PlayerZoomGeometry(), false, motion.epoch)
        }

        clock.sendFrame(0)
        yield()
        clock.sendFrame(8_333_333L)
        yield()
        assertTrue(motion.geometry.pose.y * height > 70f)
        clock.sendFrame(1_000_000_000L)
        yield()
        animation.join()
        assertEquals(PlayerZoomGeometry(), motion.geometry)
    }

    @Test(timeout = 5_000)
    fun fadeIsIndependentAndCanReverseWhileTheDockMoves() = runBlocking {
        val clock = BroadcastFrameClock()
        val motion = PlayerZoomMotion(initiallyExpanded = true)
        val window = IntSize(400, 800)
        val original = PlayerZoomGeometry.collapsed(Rect(16f, 680f, 384f, 736f), window, null)
        val resized = PlayerZoomGeometry.collapsed(Rect(16f, 700f, 384f, 752f), window, null)
        val dismiss = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            motion.animateGeometry(false, original, false, motion.epoch)
        }
        val fade = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            motion.animateOpacity(false, false, motion.epoch)
        }
        clock.sendFrame(0)
        yield()
        clock.sendFrame(200_000_000L)
        yield()
        val before = motion.geometry
        val opacity = motion.opacity
        assertTrue(opacity in .5f..<1f)

        dismiss.cancelAndJoin()
        val retarget = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            motion.animateGeometry(false, resized, false, motion.epoch)
        }
        assertEquals(before, motion.geometry)
        clock.sendFrame(216_000_000L)
        yield()
        assertTrue(motion.opacity < opacity)
        retarget.cancelAndJoin()
        fade.cancelAndJoin()
        val reverse = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            motion.animateGeometry(true, resized, false, motion.epoch)
        }
        clock.sendFrame(232_000_000L)
        yield()
        clock.sendFrame(1_232_000_000L)
        yield()
        reverse.join()
        assertEquals(PlayerZoomGeometry(), motion.geometry)
        assertTrue(motion.visible)
    }
}

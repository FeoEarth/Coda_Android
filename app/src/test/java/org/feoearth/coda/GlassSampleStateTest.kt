package org.feoearth.coda

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassSampleStateTest {
    private val size = IntSize(400, 800)

    @Test
    fun firstSampleInvalidatesAnEmptyDrawAndIdenticalMetadataKeepsItValid() {
        val state = GlassSampleState()
        val source = Any()
        state.bind(source, size)

        ObservedDraw(state).use { draw ->
            assertNull(draw.read())
            state.publish(source, size, 1f)
            Snapshot.sendApplyNotifications()
            assertEquals(1, draw.invalidations)
            assertEquals(1f, requireNotNull(draw.read()).scale, 0f)

            state.publish(source, size, 1f)
            Snapshot.sendApplyNotifications()
            assertEquals(1, draw.invalidations)

            state.publish(source, size, .7f)
            Snapshot.sendApplyNotifications()
            assertEquals(2, draw.invalidations)
            assertEquals(.7f, requireNotNull(draw.read()).scale, 0f)
        }
    }

    @Test
    fun resumedSampleInvalidatesTheDrawEvenWhenItsGeometryIsUnchanged() {
        val state = GlassSampleState()
        val source = Any()
        state.bind(source, size)
        state.publish(source, size, 1f)
        Snapshot.sendApplyNotifications()

        ObservedDraw(state).use { draw ->
            assertTrue(requireNotNull(draw.read()).fresh)
            state.pause(source)
            Snapshot.sendApplyNotifications()
            val retained = requireNotNull(draw.read())
            assertFalse(retained.fresh)
            assertEquals(size, retained.size)
            val whilePaused = draw.invalidations

            state.publish(source, size, 1f)
            Snapshot.sendApplyNotifications()
            assertEquals(whilePaused + 1, draw.invalidations)
            assertTrue(requireNotNull(draw.read()).fresh)
        }
    }

    @Test
    fun rebindingAndResizingRejectRecordingsFromThePreviousSource() {
        val state = GlassSampleState()
        val previous = Any()
        val current = Any()
        val resized = IntSize(800, 400)
        state.bind(previous, size)
        state.publish(previous, size, 1f)
        Snapshot.sendApplyNotifications()

        ObservedDraw(state).use { draw ->
            assertEquals(size, draw.read()?.size)
            state.bind(current, size)
            state.publish(previous, size, 1f)
            assertFalse(state.unbind(previous))
            Snapshot.sendApplyNotifications()
            assertEquals(1, draw.invalidations)
            assertNull(draw.read())

            state.bind(current, resized)
            state.publish(current, size, 1f)
            assertNull(state.sample)
            state.publish(current, resized, 1f)
            Snapshot.sendApplyNotifications()
            assertEquals(2, draw.invalidations)
            assertEquals(resized, draw.read()?.size)
        }
    }

    private class ObservedDraw(private val state: GlassSampleState) : AutoCloseable {
        private val observer = SnapshotStateObserver { it() }
        private val invalidate: (ObservedDraw) -> Unit = { it.invalidations++ }
        var invalidations = 0
            private set

        init {
            observer.start()
        }

        fun read(): GlassSampleState.Sample? {
            var sample: GlassSampleState.Sample? = null
            observer.observeReads(this, invalidate) { sample = state.sample }
            return sample
        }

        override fun close() {
            observer.stop()
            observer.clear()
        }
    }
}

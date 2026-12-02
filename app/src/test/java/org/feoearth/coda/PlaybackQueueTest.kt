package org.feoearth.coda

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackQueueTest {
    private val repeated = Track("1", "重复歌曲", "歌手")
    private val other = Track("2", "另一首歌", "歌手")
    private val queue = PlaybackQueue(4, listOf(QueueSlot(0, repeated), QueueSlot(2, other), QueueSlot(3, repeated)))

    @Test
    fun reordersTheDraggedOccurrenceEvenWhenSongsAreIdentical() {
        assertEquals(listOf(3, 0, 2), queue.preview(2, 0).map(QueueSlot::timelineIndex))
        assertEquals(listOf(2, 3, 0), queue.preview(0, 2).map(QueueSlot::timelineIndex))
        assertEquals(listOf(0, 2, 3), queue.slots.map(QueueSlot::timelineIndex))
    }

    @Test
    fun commitUsesTimelineIndicesWhenSomeEntriesAreHidden() {
        assertEquals(QueueMove(0, 3), queue.move(0, 2, currentGeneration = 4))
        assertEquals(QueueMove(3, 2), queue.move(2, 1, currentGeneration = 4))
    }

    @Test
    fun cancelledOrStaleDropsDoNotMoveThePlaybackQueue() {
        assertNull(queue.move(0, 2, currentGeneration = 5))
        assertNull(queue.move(0, 0, currentGeneration = 4))
        assertNull(queue.move(2, 3, currentGeneration = 4))
    }
}

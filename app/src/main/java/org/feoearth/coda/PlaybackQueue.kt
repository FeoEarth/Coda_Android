package org.feoearth.coda

internal data class QueueSlot(val timelineIndex: Int, val track: Track)

internal data class QueueMove(val from: Int, val to: Int)

internal data class PlaybackQueue(val generation: Long = 0, val slots: List<QueueSlot> = emptyList()) {
    fun move(from: Int, to: Int, currentGeneration: Long): QueueMove? {
        if (generation != currentGeneration || from == to || from !in slots.indices || to !in slots.indices) return null
        return QueueMove(slots[from].timelineIndex, slots[to].timelineIndex)
    }

    fun preview(from: Int, to: Int): List<QueueSlot> {
        if (from == to || from !in slots.indices || to !in slots.indices) return slots
        return slots.toMutableList().apply { add(to, removeAt(from)) }
    }
}

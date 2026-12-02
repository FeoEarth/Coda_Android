package org.feoearth.coda

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackRecoveryTest {
    private val song = Track("qq:123", "Song", "Artist", duration = 180_000)

    @Test
    fun cdnFailureRefreshesOfficialUrlBeforeTryingCustomAndOtherProviders() {
        val attempts = generateSequence(PlaybackAttempt.Official) {
            it.next(song, unavailable = false, customEnabled = true, alternatesEnabled = true)
        }.toList()

        assertEquals(
            listOf(PlaybackAttempt.Official, PlaybackAttempt.Refresh, PlaybackAttempt.Custom,
                PlaybackAttempt.Netease, PlaybackAttempt.Kugou, PlaybackAttempt.Bodian),
            attempts,
        )
    }

    @Test
    fun unavailableOfficialResourceSkipsUrlRefreshAndDoesNotLoop() {
        val attempts = generateSequence(PlaybackAttempt.Official) {
            it.next(song, unavailable = true, customEnabled = false, alternatesEnabled = true)
        }.toList()

        assertEquals(
            listOf(PlaybackAttempt.Official, PlaybackAttempt.Netease, PlaybackAttempt.Kugou, PlaybackAttempt.Bodian),
            attempts,
        )
    }

    @Test
    fun disabledAlternatesStillAllowCustomPlayback() {
        assertEquals(PlaybackAttempt.Custom,
            PlaybackAttempt.Refresh.next(song, unavailable = false, customEnabled = true, alternatesEnabled = false))
        assertNull(PlaybackAttempt.Custom.next(song, unavailable = false, customEnabled = true, alternatesEnabled = false))
    }

    @Test
    fun neverReplacesLocalFilesOrMatchesAnUnknownDuration() {
        assertNull(PlaybackAttempt.Official.next(song.copy(localUri = "content://audio/song"),
            unavailable = false, customEnabled = true, alternatesEnabled = true))
        assertNull(PlaybackAttempt.Refresh.next(song.copy(duration = 0),
            unavailable = false, customEnabled = false, alternatesEnabled = true))
    }
}

package org.feoearth.coda

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class PlaybackQualityTest {
    private val track = Track("17", "歌曲", "歌手")
    private val resource = URI("https://example.org/song")

    @Test
    fun previousBadgeSurvivesResolutionWithoutCarryingItsSourceOrOptions() {
        val external = PlaybackOrigin(track.copy(id = "qq:sample"), PlaybackAttempt.QQ)
        val served = DetectedQuality(AudioQuality.Lossless, 865_000, true)
        val old = PlaybackQualityState("first", track.id).resolved(external, served)
        val waiting = old.loading("second", "22")
        assertEquals(served, waiting.badge)
        assertNull(waiting.served)
        assertNull(waiting.origin)
        assertEquals("22", waiting.trackId)
        val unknown = waiting.resolved(PlaybackOrigin(track.copy(id = "22")), null)
        assertNull(unknown.badge)
        assertEquals(PlaybackQualityState(), old.loading(null, null))
    }

    @Test
    fun actualCodecAndBitrateTakePriorityOverTheRequestedTier() {
        val flac = OfficialAudio(resource, AudioQuality.HiRes)
        val lossy = decodedQuality(flac, "audio/mpeg", 44_100, 0, 128_000, 200_000)
        assertEquals(DetectedQuality(AudioQuality.Standard, 128_000), lossy)
        assertEquals(AudioQuality.HiRes, decodedQuality(null, "audio/flac", 48_000, 24, 0, 180_000)?.quality)
        assertEquals(AudioQuality.Lossless, decodedQuality(null, "audio/flac", 44_100, 16, 0, 180_000)?.quality)
        assertNull(decodedQuality(null, "audio/aac", 44_100, 0, 0, 180_000))
    }

    @Test
    fun externalOptionsRetainTheServedEstimateAndMergeDuplicateHighQualityTiers() {
        val served = DetectedQuality(AudioQuality.HiRes, 937_700, estimated = true)
        val rows = PlayerQuality.menuOptions(
            listOf(DetectedQuality(AudioQuality.Higher), DetectedQuality(AudioQuality.Extra, 320_000),
                DetectedQuality(AudioQuality.HiRes)), served,
        )
        assertEquals(listOf(AudioQuality.Extra, AudioQuality.HiRes), rows.map(DetectedQuality::quality))
        assertEquals("高解析度无损 · 约937.7 kbps", PlayerQuality.label(rows.last()))
        assertEquals("高品质 · 320 kbps", PlayerQuality.label(rows.first()))
        assertTrue(served.quality.showsPlaybackWave)
        assertFalse(AudioQuality.Extra.showsPlaybackWave)
    }

    @Test
    fun bitrateEstimateComesFromServedFileSizeAndDuration() {
        val flac = OfficialAudio(resource, null, bytes = 24_000_000)
        val format = decodedQuality(flac, "audio/flac", 44_100, 16, 0, 200_000)
        assertEquals(DetectedQuality(AudioQuality.Lossless, 960_000, true), format)
    }
}

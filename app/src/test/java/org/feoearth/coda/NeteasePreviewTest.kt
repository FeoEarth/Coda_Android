package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class NeteasePreviewTest {
    @Test
    fun onlyOfficiallyMarkedPreviewsCanUseThePreviewRoute() {
        val resource = JSONObject().put("id", 42L).put("code", 200)
            .put("url", "http://music.126.net/preview.mp3")
        assertThrows(TrackUnavailable::class.java) { Netease.playbackAddress(resource, 42, preview = true) }

        resource.put("freeTrialInfo", JSONObject().put("start", 10).put("end", 40))
        assertThrows(TrackUnavailable::class.java) { Netease.playbackAddress(resource, 42, preview = false) }
        assertThrows(TrackUnavailable::class.java) { Netease.playbackAddress(resource, 43, preview = true) }
        assertEquals("https://music.126.net/preview.mp3", Netease.playbackAddress(resource, 42, preview = true).toString())
        resource.put("url", "file:///test")
        assertThrows(TrackUnavailable::class.java) { Netease.playbackAddress(resource, 42, preview = true) }
    }

    @Test
    fun neteasePreviewFollowsEveryEnabledFullAudioOption() {
        val track = Track("42", "Song", "Artist", duration = 120_000)
        val attempts = generateSequence(PlaybackAttempt.Official) {
            it.next(track, unavailable = true, customEnabled = true, alternatesEnabled = true)
        }.toList()
        assertEquals(listOf(PlaybackAttempt.Official, PlaybackAttempt.Custom, PlaybackAttempt.QQ,
            PlaybackAttempt.Kugou, PlaybackAttempt.Bodian, PlaybackAttempt.Preview), attempts)
        assertEquals(PlaybackAttempt.Preview,
            PlaybackAttempt.Official.next(track, unavailable = true, customEnabled = false, alternatesEnabled = false))
        assertNull(PlaybackAttempt.Preview.next(track, unavailable = false, customEnabled = true, alternatesEnabled = true))
    }
}

package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun previewsAreOnlyAvailableForPublicNeteaseTracks() {
        val track = Track("42", "Song", "Artist", duration = 120_000)
        assertTrue(track.canPlayOfficialPreview())
        assertFalse(track.copy(localUri = "content://music/42").canPlayOfficialPreview())
        assertFalse(track.copy(privateCloud = true, cloudAccount = "12").canPlayOfficialPreview())
        assertFalse(track.copy(id = "qishui:42").canPlayOfficialPreview())
    }
}

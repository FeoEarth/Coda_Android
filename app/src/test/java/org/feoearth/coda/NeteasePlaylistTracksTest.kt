package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class NeteasePlaylistTracksTest {
    @Test
    fun missingTracksAreFetchedInBatchesWithPlaylistOrderPreserved() {
        val playlist = JSONObject()
            .put("tracks", JSONArray("""[{"id":2,"name":"已加载"}]"""))
            .put("trackIds", JSONArray((205 downTo 1).map { JSONObject().put("id", it) }))
        val batchSizes = mutableListOf<Int>()

        val tracks = Netease.resolvePlaylistTracks(playlist) { missing ->
            batchSizes += missing.size
            missing.reversed().map { Track(it.toString(), "曲目 $it", "") }
        }

        assertEquals(listOf(200, 4), batchSizes)
        assertEquals((205 downTo 1).map(Int::toString), tracks.map(Track::id))
        assertEquals("已加载", tracks.first { it.id == "2" }.title)
    }

    @Test
    fun embeddedTracksRemainUsableWhenReferenceArrayIsAbsent() {
        val playlist = JSONObject("""{"tracks":[{"id":2,"name":"已加载"}]}""")
        val tracks = Netease.resolvePlaylistTracks(playlist) { error("Unexpected detail request") }
        assertEquals("2", tracks.single().id)
    }
}

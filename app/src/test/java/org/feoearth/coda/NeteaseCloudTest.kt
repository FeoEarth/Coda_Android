package org.feoearth.coda

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class NeteaseCloudTest {
    @Test
    fun paginationUsesRawCountsAndKeepsCloudIdsSeparateFromPlayableIds() {
        val requested = mutableListOf<Int>()
        val cloud = NeteaseCloud.fetch { offset, limit ->
            requested += offset
            assertEquals(100, limit)
            when (offset) {
                0 -> JSONObject("""{"size":"600","maxSize":4096,"hasMore":true,"data":[
                    {"songId":"55","songName":"Personal title","simpleSong":{"id":301,"name":"Catalogue title","dt":120000}},
                    {"simpleSong":null}
                ]}""")
                2 -> JSONObject("""{"hasMore":false,"data":[
                    {"songId":55,"songName":"Duplicate"},
                    {"privateCloud":{"songId":"68","song":"My upload","artist":"House band"}}
                ]}""")
                else -> error("Unexpected offset $offset")
            }
        }
        assertEquals(listOf(0, 2), requested)
        assertEquals(600L, cloud.size)
        assertEquals(4096L, cloud.capacity)
        assertEquals(listOf(55L, 68L), cloud.songs.map(CloudSong::cloudId))
        assertEquals(listOf("301", "68"), cloud.songs.map { it.track.id })
        assertEquals(listOf("Personal title", "My upload"), cloud.songs.map { it.track.title })
    }

    @Test
    fun repeatedIncompletePageFailsWithAnError() {
        assertThrows(IOException::class.java) {
            NeteaseCloud.fetch { _, _ -> JSONObject("""{"hasMore":true,"data":[{"songId":80}]}""") }
        }
    }

    @Test
    fun uploadTargetsRequireFirstPartyHostsAndEscapeTheObjectKey() {
        val bucket = "audio"
        assertNull(NeteaseCloud.uploadTarget(listOf("https://127.net.example.org", "https://id@host.127.net"), bucket, "song"))
        assertEquals(
            "https://upload.127.net/audio/path%2Fmy%20song%23%3F?offset=0&complete=true&version=1.0",
            NeteaseCloud.uploadTarget(listOf("http://upload.127.net"), bucket, "path/my song#?"),
        )
    }
}

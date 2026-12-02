package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class NeteaseSubscriptionsTest {
    @Test
    fun pagesAdvanceByTheServerRowCountAndDeduplicateOverlappingAlbums() {
        val offsets = mutableListOf<Int>()
        val entries = Netease.fetchSubscriptionPages(CatalogKind.Albums) { offset, _ ->
            offsets += offset
            when (offset) {
                0 -> JSONObject("""{"hasMore":true,"data":[
                    {"id":32,"name":"第一张","cover":"http://p1.music.126.net/a.jpg","artists":[{"name":"甲"},{"name":"乙"}]},
                    {"id":0,"name":"无效条目"}
                ]}""")
                2 -> JSONObject("""{"hasMore":false,"data":[
                    {"id":32,"name":"重复条目"},{"id":74,"name":"第二张","artist":{"name":"丙"}}
                ]}""")
                else -> error("Unexpected page $offset")
            }
        }

        assertEquals(listOf(0, 2), offsets)
        assertEquals(listOf(32L, 74L), entries.map { it.id })
        assertEquals(listOf("甲 / 乙", "丙"), entries.map { it.subtitle })
        assertEquals("https://p1.music.126.net/a.jpg", entries.first().artwork)
    }

    @Test
    fun readsArtistArtworkAndUsesCountWhenHasMoreIsMissing() {
        val entries = Netease.fetchSubscriptionPages(CatalogKind.Artists) { offset, _ ->
            if (offset == 0) JSONObject("""{"count":2,"data":[{"id":2,"name":"甲","avatar":"https://music.126.net/artist"}]}""")
            else JSONObject("""{"count":2,"data":[{"id":4,"name":"乙"}]}""")
        }

        assertEquals(listOf(2L, 4L), entries.map { it.id })
        assertEquals("https://music.126.net/artist", entries.first().artwork)
        assertEquals(CatalogKind.Artists, entries.first().kind)
    }

    @Test
    fun distinguishesAnEmptyCollectionFromABrokenResponse() {
        assertEquals(emptyList<CatalogEntry>(), Netease.fetchSubscriptionPages(CatalogKind.Artists) { _, _ ->
            JSONObject("""{"data":[]}""")
        })
        assertThrows(IOException::class.java) {
            Netease.fetchSubscriptionPages(CatalogKind.Artists) { _, _ -> JSONObject("""{"code":200}""") }
        }
        assertThrows(IOException::class.java) {
            Netease.fetchSubscriptionPages(CatalogKind.Artists) { _, _ ->
                JSONObject("""{"hasMore":true,"data":[{"id":2,"name":"同一页"}]}""")
            }
        }
    }
}

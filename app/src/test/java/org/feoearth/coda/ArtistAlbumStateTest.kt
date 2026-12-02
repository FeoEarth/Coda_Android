package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtistAlbumStateTest {
    private val first = CatalogEntry(1, "第一张", "", null, CatalogKind.Albums)
    private val second = CatalogEntry(2, "第二张", "", null, CatalogKind.Albums)

    @Test
    fun pagesKeepOrderAndSkipDuplicateAlbums() {
        val pageOne = ArtistAlbumState().append(ArtistAlbumPage(listOf(first), "20"))
        val pageTwo = pageOne.append(ArtistAlbumPage(listOf(first, second), "40"))

        assertEquals(listOf(first, second), pageTwo.entries)
        assertEquals("40", pageTwo.next)
    }

    @Test
    fun repeatingCursorDoesNotAllowAnotherRequest() {
        val pageOne = ArtistAlbumState().append(ArtistAlbumPage(listOf(first), "a"))
        val pageTwo = pageOne.append(ArtistAlbumPage(listOf(second), "b"))
        val pageThree = pageTwo.append(ArtistAlbumPage(emptyList(), "a"))

        assertEquals(listOf(first, second), pageThree.entries)
        assertNull(pageThree.next)
    }

    @Test
    fun qishuiAdvancesUsingTheReturnedCursor() {
        val artist = CatalogEntry(10, "歌手", "", null, CatalogKind.Artists, MusicProvider.Qishui)
        val body = JSONObject("""{"albums":[{"id":"21","name":"专辑"}],"has_more":true,"next_cursor":"opaque"}""")
        val page = Qishui.parseArtistAlbumPage(artist, "", body)

        assertEquals(21L, page.entries.single().id)
        assertEquals("opaque", page.next)
        assertNull(Qishui.parseArtistAlbumPage(artist, "opaque", body).next)
        assertNull(Qishui.parseArtistAlbumPage(artist, "", body.put("has_more", false)).next)
    }

    @Test
    fun qishuiRecognizesSuccessWithNoAlbumsAtTheEnd() {
        val artist = CatalogEntry(10, "歌手", "", null, CatalogKind.Artists, MusicProvider.Qishui)
        val body = JSONObject("""{"next_cursor":"146","status_info":{"now":1796255719}}""")
        val page = Qishui.parseArtistAlbumPage(artist, "146", body)

        assertEquals(emptyList<CatalogEntry>(), page.entries)
        assertNull(page.next)
    }
}

package org.feoearth.coda

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabletSidebarLibraryTest {
    private val owned = CatalogEntry(10, "创建的", "", null, CatalogKind.Playlists, owned = true)
    private val liked = owned.copy(id = 11, title = "我喜欢", likedList = true)
    private val saved = owned.copy(id = 12, title = "收藏的", owned = false)

    @Test
    fun guestsSeeOnlyDownloadsOnSupportedPlatforms() {
        val netease = tabletSidebarLibrary(MusicProvider.Netease, false, listOf(liked, owned, saved))
        assertEquals(listOf(PhonePage.Downloads), netease.shortcuts)
        assertTrue(netease.owned.isEmpty() && netease.saved.isEmpty())
        assertNull(netease.liked)
        assertFalse(netease.canCreate)
        assertTrue(tabletSidebarLibrary(MusicProvider.QQ, false, emptyList()).shortcuts.isEmpty())
    }

    @Test
    fun neteaseShowsTheOriginalLibraryOrderAndKeepsLikedSongsOutOfPlaylistGroups() {
        val stale = owned.copy(id = 13, provider = MusicProvider.QQ)
        val library = tabletSidebarLibrary(MusicProvider.Netease, true, listOf(liked, owned, saved, owned, stale))

        assertEquals(listOf(PhonePage.LikedSongs, PhonePage.Downloads, PhonePage.OnlineHistory,
            PhonePage.Collections, PhonePage.Cloud), library.shortcuts)
        assertEquals(liked, library.liked)
        assertEquals(listOf(owned), library.owned)
        assertEquals(listOf(saved), library.saved)
        assertTrue(library.canCreate)
    }

    @Test
    fun qishuiSeparatesOwnedFromSavedAndSupportsCreatingWithoutShowingCloud() {
        val qishui = MusicProvider.Qishui
        val qishuiOwned = owned.copy(provider = qishui)
        val qishuiSaved = saved.copy(provider = qishui)
        val qishuiLiked = liked.copy(provider = qishui)
        val library = tabletSidebarLibrary(qishui, true, listOf(qishuiLiked, qishuiSaved, qishuiOwned))
        assertEquals(listOf(PhonePage.LikedSongs, PhonePage.OnlineHistory, PhonePage.Collections), library.shortcuts)
        assertEquals(qishuiLiked, library.liked)
        assertEquals(listOf(qishuiOwned), library.owned)
        assertEquals(listOf(qishuiSaved), library.saved)
        assertTrue(library.canCreate)
    }
}

package org.feoearth.coda

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AggregateSearchTest {
    private val providers = MusicProvider.entries

    private fun song(id: String = "a", title: String = "晴天", artist: String = "周杰倫",
        album: String = "葉惠美", duration: Long = 240_000, fee: Int = 0) =
        Track(id, title, artist, album, duration = duration, fee = fee)

    private fun same(left: Track, right: Track) = SearchIdentity.song(left)?.let { identity ->
        SearchIdentity.song(right)?.matches(identity)
    } == true

    @Test fun recordingIdentityRequiresAlbumMainCreditAndDuration() {
        val original = song()
        assertTrue(same(original, song(title = "晴天 (专辑版)", artist = "周杰伦", album = "叶惠美 (Deluxe)")))
        assertTrue(same(original, song(duration = 243_000)))
        assertFalse(same(original, song(duration = 243_001)))
        assertFalse(same(original, song(album = "")))
        assertFalse(same(original, song(album = "合辑")))
        assertFalse(same(original, song(artist = "仿唱者 / 周杰伦")))
        assertFalse(same(original, song(title = "晴天 (Live)")))
        assertFalse(same(original, song(title = "晴天 (Remix)")))
        assertFalse(same(song(title = "晴天 (Live)"), song(title = "晴天 (Live)", duration = 241_001)))
    }

    @Test fun artistAliasesAndAlbumSizesKeepTheirOwnSemantics() {
        fun artist(name: String) = SearchIdentity.collection(CatalogEntry(1, name, "", null, CatalogKind.Artists))
        assertTrue(artist("Taylor Swift (泰勒·斯威夫特)")!!.matches(artist("泰勒·斯威夫特")!!))
        assertTrue(artist("周杰倫")!!.matches(artist("周杰伦")!!))
        assertNull(artist("周杰伦."))
        assertNull(artist("周杰伦♚"))
        fun album(size: Int, title: String = "葉惠美") = SearchIdentity.collection(
            CatalogEntry(1, title, "周杰倫", null, CatalogKind.Albums, trackCount = size))!!
        assertTrue(album(10).matches(album(8, "叶惠美")))
        assertFalse(album(10).matches(album(1)))
        assertFalse(album(10).matches(album(10, "叶惠美 (Deluxe)")))
    }

    @Test fun stableRowsPreferPlaybackAtPublicationAndRetainVersions() {
        val groups = SearchGroups(providers, SearchIdentity::song, { it.fee == 0 }, true)
        groups.append(listOf(
            SearchGroups.Hit(MusicProvider.Netease, song(id = "paid", fee = 1), 0),
            SearchGroups.Hit(MusicProvider.QQ, song(id = "qq:free"), 3),
            SearchGroups.Hit(MusicProvider.Netease, song(id = "other", title = "其他"), 1),
        ))
        assertEquals(listOf("qq:free", "other"), groups.results.map { it.first.id })
        groups.append(listOf(SearchGroups.Hit(MusicProvider.Kugou, song(id = "kugou:late"), 0)))
        assertEquals("qq:free", groups.results.first().first.id)
        assertEquals(listOf("qq:free", "paid", "kugou:late"), groups.results.first().second.map { it.id })
    }

    @Test fun identicalPlaylistNamesAndProviderIDsStaySeparate() {
        val groups = SearchGroups(providers, SearchIdentity::collection, { true })
        val list = CatalogEntry(1, "华语金曲", "", null, CatalogKind.Playlists)
        groups.append(listOf(SearchGroups.Hit(MusicProvider.Netease, list, 0),
            SearchGroups.Hit(MusicProvider.QQ, list.copy(provider = MusicProvider.QQ), 0)))
        assertEquals(2, groups.results.map { it.first.searchKey() }.distinct().size)
    }

    @Test fun slowAndFailedSourcesDoNotMoveRowsAndCanPageOrRetryIndependently() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var qqAttempts = 0
        val cursors = mutableListOf<Int?>()
        val search = AggregateSearch(this, { providers }, fetch = { platform, _, _, offset ->
            when (platform) {
                MusicProvider.Netease -> {
                    cursors += offset
                    if (offset == null) CatalogResults(listOf(song()), nextOffset = 30)
                    else CatalogResults(listOf(song(id = "next", title = "稻香")))
                }
                MusicProvider.QQ -> {
                    if (++qqAttempts == 1) error("offline")
                    CatalogResults(listOf(song(id = "qq:again")))
                }
                MusicProvider.Qishui -> {
                    gate.await()
                    CatalogResults(listOf(song(id = "qishui:late")))
                }
                else -> CatalogResults()
            }
        }, grace = 50)
        try {
            search.search("晴天", CatalogKind.Songs)
            eventually { search.result("晴天", CatalogKind.Songs).data != null }
            assertTrue(MusicProvider.QQ in search.result("晴天", CatalogKind.Songs).failed)
            search.more("晴天", CatalogKind.Songs)
            gate.complete(Unit)
            eventually { search.result("晴天", CatalogKind.Songs).data?.tracks?.size == 2 }
            search.more("晴天", CatalogKind.Songs, retry = true)
            eventually { search.result("晴天", CatalogKind.Songs).songVersions["a"]?.size == 3 }
            assertEquals(listOf(null, 30), cursors)
            assertEquals(listOf("a", "next"), search.result("晴天", CatalogKind.Songs).data?.tracks?.map { it.id })
        } finally { search.clear() }
    }

    @Test fun changingQueryCancelsOldRequestsWithoutPublishingTheirRows() = runBlocking {
        val oldStarted = CompletableDeferred<Unit>()
        val oldCancelled = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val search = AggregateSearch(this, { listOf(MusicProvider.Netease) }, fetch = { _, query, _, _ ->
            if (query == "old") {
                oldStarted.complete(Unit)
                try { never.await() } finally { oldCancelled.complete(Unit) }
            }
            CatalogResults(listOf(song(title = query)))
        })
        try {
            search.search("old", CatalogKind.Songs)
            withTimeout(1000) { oldStarted.await() }
            search.invalidate("new")
            search.search("new", CatalogKind.Songs)
            withTimeout(1000) { oldCancelled.await() }
            eventually { search.result("new", CatalogKind.Songs).data?.tracks?.single()?.title == "new" }
            assertNull(search.result("old", CatalogKind.Songs).data)
        } finally { search.clear() }
    }

    @Test fun bodianUsesAFullSongPageWhenTheReportedTotalIsTooSmall() {
        assertEquals(1, bodianSearchNext(CatalogKind.Songs, 0, 20, 20, 20))
        assertEquals(2, bodianSearchNext(CatalogKind.Songs, 1, 20, 20, 20))
        assertNull(bodianSearchNext(CatalogKind.Songs, 2, 20, 0, 20))
        assertNull(bodianSearchNext(CatalogKind.Artists, 0, 20, 20, 20))
    }

    @Test fun qishuiDecodesEveryResourceTypeWithItsServerCursor() {
        fun group(entity: String, item: JSONObject): List<JSONObject> = listOf(JSONObject().put("data",
            JSONArray().put(JSONObject().put("entity", JSONObject().put(entity, item)))))
        val item = JSONObject().put("id", "100").put("name", "示例").put("count_tracks", 12)
        for ((kind, entity) in listOf(CatalogKind.Artists to "artist", CatalogKind.Albums to "album", CatalogKind.Playlists to "playlist")) {
            val page = Qishui.searchPage(group(entity, item), entity, kind, 2)
            assertEquals(2, page.nextOffset)
            assertEquals(100L, page.entries.single().id)
            assertEquals(12, page.entries.single().trackCount)
        }
        val song = Qishui.searchPage(group("track_wrapper", JSONObject().put("track", item)), "track", CatalogKind.Songs, null)
        assertEquals("qishui:100", song.tracks.single().id)
    }

    @Test fun selectedPlatformPreservesExactRowsAndCursorsAcrossScopeChanges() = runBlocking {
        val calls = mutableListOf<Pair<MusicProvider, Int?>>()
        val a = song("123")
        val b = a.copy(id = "124")
        val c = a.copy(id = "125")
        val search = AggregateSearch(this, { listOf(MusicProvider.Netease, MusicProvider.QQ) }, fetch = { platform, _, _, offset ->
            calls += platform to offset
            when {
                platform == MusicProvider.QQ -> CatalogResults()
                offset == null -> CatalogResults(listOf(a, b), nextOffset = 20)
                offset == 20 -> CatalogResults(listOf(a), nextOffset = 40)
                else -> CatalogResults(listOf(c))
            }
        })
        try {
            search.select(MusicProvider.Netease)
            search.search("晴天", CatalogKind.Songs)
            eventually { search.result("晴天", CatalogKind.Songs).data?.tracks == listOf(a, b) }
            search.select(null)
            search.search("晴天", CatalogKind.Songs)
            eventually { search.result("晴天", CatalogKind.Songs).data?.tracks == listOf(a) }
            search.select(MusicProvider.Netease)
            assertEquals(listOf(a, b), search.result("晴天", CatalogKind.Songs).data?.tracks)
            search.more("晴天", CatalogKind.Songs)
            eventually { (MusicProvider.Netease to 20) in calls && !search.result("晴天", CatalogKind.Songs).loadingMore }
            search.more("晴天", CatalogKind.Songs)
            eventually { search.result("晴天", CatalogKind.Songs).data?.tracks == listOf(a, b, c) }
            assertEquals(2, calls.count { it == (MusicProvider.Netease to null) })
        } finally {
            search.clear()
        }
    }

    private suspend fun eventually(check: () -> Boolean) = withTimeout(2000) {
        while (!check()) delay(1)
    }
}

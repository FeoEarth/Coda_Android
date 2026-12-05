package org.feoearth.coda

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LyricRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val song = Track("1234", "一首歌", "歌手", "专辑", duration = 40_000,
        artists = listOf(TrackArtist("歌手", 18)))
    private val lines = listOf("今天一起前进", "眼中还有光芒", "继续向前奔跑", "我们不会停留", "希望就在身旁", "直到天亮时分")

    @Test
    fun traditionalNamesCatalogAliasesAndIsrcGateWrongRecordings() {
        val track = song.copy(title = "夏天（电影插曲）", artist = "久石譲", artists = listOf(TrackArtist("久石譲", 18)),
            aliases = listOf("Summer"), isrc = "JPA991234567")
        val hit = track.copy(id = "qq:MidX", title = "Summer", artist = "久石讓", artists = emptyList(),
            duration = track.duration + 300)
        assertEquals(LyricConfidence.Recording, LyricMatching.match(track, hit)?.confidence)
        assertNotNull(LyricMatching.match(track, hit.copy(artist = "Joe Hisaishi", isrc = null),
            aliases = mapOf(18L to listOf("Joe Hisaishi")), instrumental = false))
        assertNull(LyricMatching.match(track, hit.copy(title = "Summer (Remix)")))
        assertNull(LyricMatching.match(track, hit.copy(isrc = "JPA991234568")))
        assertNull(LyricMatching.match(track, hit.copy(isrc = null, artist = "Another", duration = track.duration + 400),
            instrumental = false))
        assertNull(LyricMatching.match(track.copy(title = "Summer (Artist A Remix)"), hit.copy(title = "Summer (Artist B Remix)")))
        assertNull(LyricMatching.match(track.copy(title = "Summer (Live 2022)"), hit.copy(title = "Summer (Live 2023)")))
        assertTrue(LyricMatching.keywords(track).any { it.contains("久石让") })
        assertNotNull(LyricMatching.match(song.copy(title = "一首歌 (Live)"), song.copy(duration = song.duration + 800)))
        assertNull(LyricMatching.match(song, song.copy(title = "一首歌 (Live)")))
    }

    @Test
    fun nativeLrcIsPublishedBeforeTheHigherQualityQrcAndOfflineCache() = runBlocking {
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        val wrong = song.copy(id = "qq:bad", title = "一首歌 (伴奏)")
        val matching = song.copy(id = "qq:match")
        val empty = song.copy(id = "qq:empty", duration = 39_800)
        val gateway = object : LyricGateway {
            override suspend fun artistAliases(id: Long) = emptyList<String>()
            override suspend fun search(source: LyricSource, keyword: String): List<LyricHit> {
                requested += source.name
                return if (source == LyricSource.QQ) listOf(wrong, empty, matching).map { LyricHit(source, it) } else emptyList()
            }

            override suspend fun fetch(hit: LyricHit): TrackLyrics {
                requested += hit.recording.id
                return when (hit.recording.id) {
                    song.id -> plain()
                    empty.id -> TrackLyrics("", "", "", "")
                    matching.id -> precise()
                    else -> error("An accompaniment must fail the metadata gate")
                }
            }
        }
        val cache = LyricCache(folder.newFolder())
        val model = LyricRepository(gateway, cache, { track, _ -> LocalLyricInputs(track, emptyMap()) })
        val progressive = mutableListOf<LyricSource>()
        val summary = model.resolve(LyricRequest(song), false) { progressive += it.source }
        assertEquals(listOf(LyricSource.Netease, LyricSource.QQ), progressive)
        assertEquals(LyricSource.QQ, summary.selection?.source)
        assertTrue("Kugou" !in requested)
        assertTrue("qq:bad" !in requested)
        requested.clear()

        val cold = LyricRepository(gateway, cache, { track, _ -> LocalLyricInputs(track, emptyMap()) }, connected = { false })
        val offline = cold.resolve(LyricRequest(song), false) { }
        assertEquals(summary.selection?.document, offline.selection?.document)
        assertEquals(summary.selection?.quality, offline.selection?.quality)
        assertTrue(requested.isEmpty())
    }

    @Test
    fun aManualSourceNeverQueriesAnotherAndNativeInstrumentalIsFinal() = runBlocking {
        val providers = mutableListOf<LyricSource>()
        val gateway = object : LyricGateway {
            override suspend fun artistAliases(id: Long) = emptyList<String>()
            override suspend fun search(source: LyricSource, keyword: String): List<LyricHit> {
                providers += source
                return emptyList()
            }
            override suspend fun fetch(hit: LyricHit): TrackLyrics {
                providers += hit.source
                return TrackLyrics("", "", "", "", instrumental = true)
            }
        }
        val cache = LyricCache(folder.newFolder())
        val repository = LyricRepository(gateway, cache, { track, _ -> LocalLyricInputs(track, emptyMap()) })
        assertNull(repository.resolve(LyricRequest(song, LyricChoice(LyricSource.QQ)), true) { }.selection)
        assertEquals(setOf(LyricSource.QQ), providers.toSet())
        providers.clear()
        assertTrue(repository.resolve(LyricRequest(song), true) { }.selection?.document?.instrumental == true)
        assertEquals(listOf(LyricSource.Netease), providers)
    }

    @Test
    fun localNetworkSettingDoesNotSuppressEmbeddedLyrics() = runBlocking {
        val local = song.copy(id = "local:test", localUri = "content://audio/test")
        val gateway = object : LyricGateway {
            override suspend fun artistAliases(id: Long): List<String> = error("Automatic search is disabled")
            override suspend fun search(source: LyricSource, keyword: String): List<LyricHit> = error("Automatic search is disabled")
            override suspend fun fetch(hit: LyricHit): TrackLyrics = error("Automatic search is disabled")
        }
        val repository = LyricRepository(gateway, LyricCache(folder.newFolder()),
            { track, _ -> LocalLyricInputs(track, mapOf(LyricSource.Embedded to Lyrics.document(plain()))) })
        val result = repository.resolve(LyricRequest(local), false) { }.selection
        assertEquals(LyricSource.Embedded, result?.source)
        assertEquals(lines, result?.document?.lines?.map(LyricLine::text))
    }

    @Test
    fun stableCrossSourceAlignmentSuppliesRecoveredWordWithoutRetimingOtherWordsOrForcingAMismatch() {
        val text = listOf("先唱一声", "夜里有光", "一起回家", "回到此处")
        val base = text.mapIndexed { index, t ->
            val at = 1_000L + 4_000L * index
            LyricLine(at, t, syllables = t.mapIndexed { i, c ->
                LyricSyllable(at + i * 210L, 210L, c.toString(),
                    if (i == 1 && index == 1) LyricTimingOrigin.Inferred else LyricTimingOrigin.Original)
            }, duration = 840)
        }
        val donor = base.mapIndexed { index, row ->
            row.copy(time = row.time + 80, translation = if (index == 1) "At night" else null,
                syllables = row.syllables.map { it.copy(time = it.time + 80, timing = LyricTimingOrigin.Original) })
        }.toMutableList().apply {
            val row = this[1]
            this[1] = row.copy(syllables = row.syllables.mapIndexed { j, word ->
                if (j == 1) word.copy(time = word.time + 25, duration = 185) else word
            })
        }
        val own = selection(LyricSource.Netease, base)
        val secondary = selection(LyricSource.QQ, donor)
        val merged = LyricFusion.supplement(own, secondary, song.duration)
        assertEquals(own.document.lines[1].syllables[0], merged.document.lines[1].syllables[0])
        assertEquals(LyricTimingOrigin.AlignedSource, merged.document.lines[1].syllables[1].timing)
        assertEquals(base[1].syllables[1].time + 25, merged.document.lines[1].syllables[1].time)
        assertEquals("At night", merged.document.lines[1].translation)
        assertEquals(setOf(LyricSource.QQ), merged.supplementalSources)
        val zeroBurst = base.toMutableList().apply {
            this[1] = this[1].copy(syllables = this[1].syllables.map {
                it.copy(time = this[1].time, duration = 0, timing = LyricTimingOrigin.Original, authoredOnset = true)
            })
        }
        val repairedBurst = LyricTimelinePreparation.prepare(zeroBurst)
        assertFalse(repairedBurst[1].hasPlayableWordTiming)
        val restoredFromDonor = LyricFusion.supplement(selection(LyricSource.Netease, repairedBurst), secondary, song.duration)
        assertTrue(restoredFromDonor.document.lines[1].hasPlayableWordTiming)
        assertEquals(LyricTimingOrigin.AlignedSource, restoredFromDonor.document.lines[1].syllables[1].timing)
        val shifted = donor.mapIndexed { index, row -> row.copy(time = row.time + 500 * index) }
        assertEquals(own, LyricFusion.supplement(own, selection(LyricSource.QQ, shifted), song.duration))
    }

    @Test(timeout = 5_000)
    fun lateCancelledTrackCannotPublishAndDuplicateTrackUpdatesCoalesce() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Unit>()
        val b = song.copy(id = "5678")
        var launches = 0
        val resolver = object : LyricResolver {
            override suspend fun resolve(request: LyricRequest, refresh: Boolean, update: (LyricSelection) -> Unit): LyricResolution {
                launches++
                val result = selection(LyricSource.Netease, Lyrics.parse("[00:01]${request.track.id}"))
                if (request.track.id == song.id) withContext(NonCancellable) {
                    entered.complete(Unit)
                    late.await()
                    update(result)
                } else update(result)
                return LyricResolution(result)
            }
            override suspend fun manualSearch(track: Track, source: LyricSource, query: String) = emptyList<LyricHit>()
        }
        val store = LyricsStore(CoroutineScope(coroutineContext), resolver, MemoryLyricPreferences())
        store.setTrack(song)
        entered.await()
        store.setTrack(song)
        store.setTrack(b)
        yield()
        assertEquals(b.id, store.state.trackId)
        assertEquals(LyricStatus.Ready, store.state.status)
        late.complete(Unit)
        yield()
        assertEquals(listOf(b.id), store.state.document?.lines?.map(LyricLine::text))
        assertEquals(2, launches)
        assertFalse(store.forTrack(song).resolved)
    }

    @Test
    fun userImportSurvivesCacheQuotaAndKeepsItsTimingOrigin() {
        val cache = LyricCache(folder.newFolder(), maxFiles = 1)
        val document = LyricDocument(listOf(LyricLine(1200, "詞", syllables = listOf(
            LyricSyllable(1200, 300, "詞", LyricTimingOrigin.Inferred)))))
        cache.keepImport(song.id, document)
        val first = selection(LyricSource.QQ, Lyrics.parse("[00:01]First"))
        cache.write("one", first, 1000)
        cache.write("two", first, 2000)
        assertEquals(1, listOfNotNull(cache.read("one"), cache.read("two")).size)
        assertEquals(document, cache.imported(song.id))
    }

    @Test
    fun oldFusionCacheIsIgnoredWhileUserImportsRemainAvailable() {
        val root = folder.newFolder()
        val cache = LyricCache(root)
        val track = selection(LyricSource.Netease, Lyrics.parse("[00:01]一行"))
        cache.keepImport(song.id, track.document)
        cache.write("request", track, 1000)
        assertTrue(root.resolve("matches-v3").renameTo(root.resolve("matches-v2")))

        val reopened = LyricCache(root)
        assertNull(reopened.read("request"))
        assertEquals(track.document, reopened.imported(song.id))
    }

    private fun selection(source: LyricSource, rows: List<LyricLine>): LyricSelection {
        val document = LyricDocument(rows)
        return LyricSelection(source, song, document, LyricMatch(104.0, LyricConfidence.Direct),
            LyricQuality.evaluate(document, song.duration))
    }

    private fun plain() = TrackLyrics(lines.mapIndexed { i, text -> formatLyricTime(2_000L + 6_000 * i) + text }.joinToString("\n"),
        "", "", "")

    private fun precise() = plain().copy(timed = lines.mapIndexed { i, text ->
        val at = 2_000L + 6_000 * i
        "[$at,1600]" + text.mapIndexed { pos, char -> "(${at + pos * 220},220,0)$char" }.joinToString("")
    }.joinToString("\n"))

    private class MemoryLyricPreferences : LyricPreferences {
        private val map = mutableMapOf<String, LyricChoice>()
        override var localNetwork = false
        override var folder: String? = null
        override fun choice(trackId: String) = map[trackId] ?: LyricChoice()
        override fun save(trackId: String, choice: LyricChoice) { map[trackId] = choice }
    }
}

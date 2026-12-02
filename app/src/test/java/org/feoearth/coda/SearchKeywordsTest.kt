package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchKeywordsTest {
    @Test
    fun defaultSearchUsesTheRealKeywordAndAutocompleteKeepsProviderOrder() {
        val home = JSONObject("""{"data":{"showKeyword":"大家都在搜 夜曲","realkeyword":"夜曲"}}""")
        assertEquals(listOf("夜曲"), SearchKeywords.netease(home, true))
        val result = JSONObject("""{"result":{"songs":[{"name":"夜曲"}],"artists":[{"name":"周杰伦"}],
            "albums":[{"name":"十一月的萧邦"}],"playlists":[{"name":"经典"}]}}""")
        assertEquals(listOf("夜曲", "周杰伦", "十一月的萧邦", "经典"), SearchKeywords.netease(result, false))
    }

    @Test
    fun qqOnlyUsesQuerySuggestionsAndBodianSortsHotWords() {
        val qq = JSONObject("""{"items":[{"type":1,"hint":"ignored"},{"type":0,"hint":"Example"}]}""")
        assertEquals(listOf("Example"), SearchKeywords.qq(qq, false))
        val bodian = JSONObject("""{"hotWord":[{"sort":2,"key":"Second"},{"sort":1,"key":"First"}]}""")
        assertEquals(listOf("First", "Second"), SearchKeywords.bodian(bodian, true))
    }

    @Test
    fun kugouReadsEveryHintGroup() {
        val data = JSONObject("""{"data":[{"RecordDatas":[{"HintInfo":"First"}]},
            {"RecordDatas":[{"hintinfo":"Second"}]}],"extra":{"HintInfo":"ignored"}}""")
        assertEquals(listOf("First", "Second"), SearchKeywords.kugou(data, false))
    }

    @Test
    fun qishuiCanOpenAnEntityButDoesNotTreatAnUnrelatedGroupAsItsId() {
        val response = JSONObject("""{"sugs":[
            {"suggestion":"Singer","content_type":"artist","group_id":"7","entity":{"artist":{"id":"7333"}}},
            {"suggestion":"Album","content_type":"album","group_id":"8","entity":{}},
            {"suggestion":"Playlist","content_type":"playlist","entity":{"playlist":{"id":"9333"}}}
        ]}""")
        val results = SearchKeywords.select(Qishui.keywordRows(response), "Singer")
        assertEquals(listOf("Singer", "Album", "Playlist"), results.map(SearchKeyword::text))
        assertEquals(CatalogKind.Artists, results[0].collection?.kind)
        assertEquals(7333L, results[0].collection?.id)
        assertNull(results[1].collection)
        assertEquals(CatalogKind.Playlists, results[2].collection?.kind)
        val hot = JSONObject("""{"suggest_words":[{"keyword":"Track","group_id":"1234","type":"track"}]}""")
        assertEquals("qishui:1234", Qishui.keywordRows(hot).single().track?.id)
    }

    @Test
    fun wordsAreTrimmedDeduplicatedAndBounded() {
        val input = listOf(SearchKeyword("  same "), SearchKeyword(""), SearchKeyword(" A "), SearchKeyword("A")) +
            (1..10).map { SearchKeyword("Word $it") }
        val result = SearchKeywords.select(input, "same")
        assertEquals(8, result.size)
        assertEquals("A", result.first().text)
        assertEquals("Word 7", result.last().text)
    }

    @Test
    fun qqArtistAndAlbumDetailsKeepTheirProviderMids() {
        val artist = QQMusic.catalogEntry(JSONObject("""{"singerID":5,"singerMID":"aB01","singerName":"Singer"}"""),
            CatalogKind.Artists)
        val album = QQMusic.catalogEntry(JSONObject("""{"albumMid":"b03","albumName":"Album","singerName":"Singer"}"""),
            CatalogKind.Albums)
        assertEquals(5L, artist?.id)
        assertEquals("aB01", artist?.remoteKey)
        assertEquals(MusicProvider.QQ, artist?.provider)
        assertEquals("b03", album?.remoteKey)
        assertEquals("Singer", album?.subtitle)
        assertNull(QQMusic.catalogEntry(JSONObject("""{"name":"Unopenable","mid":"invalid/id"}"""), CatalogKind.Albums))
    }
}

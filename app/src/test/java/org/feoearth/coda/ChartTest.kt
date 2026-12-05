package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ChartTest {
    @Test
    fun qqOverviewFiltersNonSongChartsAndKeepsTheProviderId() {
        val response = JSONObject("""{"data":{"topList":[
            {"id":26,"topTitle":"热歌榜","picUrl":"http://example.org/chart.jpg","songList":[{"songname":"第一首"}]},
            {"id":26,"topTitle":"重复"},{"id":201,"topTitle":"视频榜"},{"id":75,"topTitle":"节目榜"},
            {"id":90,"title":"电台榜"},{"id":91,"title":"精选 MV"},{"id":92,"title":"有声推荐"},{"id":0,"title":"无效"}
        ]}}""")
        assertEquals(CatalogEntry(26, "热歌榜", "第一首", "https://example.org/chart.jpg",
            CatalogKind.Playlists, MusicProvider.QQ, isChart = true), QQMusic.chartEntries(response).single())
    }

    @Test
    fun qqJoinsChartPositionsToSongMetadataById() {
        val response = JSONObject("""{
            "data":{"song":[{"songId":"43"},{"songId":99},{"songId":42},{"songId":43}]},
            "songInfoList":[{"id":42,"mid":"second","name":"第二首"},
                {"id":43,"mid":"first","name":"第一首","file":{"media_mid":"audio"},"interval":180},
                {"id":44,"mid":"extra","name":"榜外歌曲"}]
        }""")
        val tracks = QQMusic.rankedTracks(response)
        assertEquals(listOf("qq:first", "qq:second"), tracks.map(Track::id))
        assertEquals("audio", tracks.first().mediaMid)
        assertEquals("43", tracks.first().providerSongID)
        assertEquals(180000L, tracks.first().duration)
    }

    @Test
    fun qqLegacyChartAdvancesByRawRowsWhenTheServerCapsPages() {
        val offsets = mutableListOf<Int>()
        val tracks = QQMusic.legacyRankedTracks { offset, _ ->
            offsets.add(offset)
            val rows = when (offset) {
                0 -> """[{"data":{"songmid":"one","songid":1,"songname":"甲"}},{"data":{"songmid":"one","songid":1}}]"""
                2 -> """[{"data":{"songmid":"two","songid":2,"songname":"乙"}}]"""
                else -> throw AssertionError("Unexpected chart offset $offset")
            }
            JSONObject("""{"total_song_num":3,"songlist":$rows}""")
        }
        assertEquals(listOf(0, 2), offsets)
        assertEquals(listOf("qq:one", "qq:two"), tracks.map(Track::id))
    }

    @Test
    fun kugouUsesTheRankIdFromEitherOverview() {
        val api = JSONObject("""{"status":1,"data":{"info":[
            {"id":2,"rankid":8888,"rankname":"TOP500","update_frequency":"每天","imgurl":"http://example.org/{size}/a.jpg"},
            {"rankid":8888,"rankname":"重复"},{"rankid":0,"rankname":"无效"}
        ]}}""")
        val chart = Kugou.chartEntries(api).single()
        assertEquals(CatalogEntry(8888, "TOP500", "每天", "https://example.org/400/a.jpg",
            CatalogKind.Playlists, MusicProvider.Kugou, isChart = true), chart)
        val html = """<a title="R&amp;B 榜" href="http://www.kugou.com/yy/rank/home/1-8888.html?from=rank">
            <span style="background-image:url(https://example.org/cover.png)"></span></a>"""
        assertEquals(chart.copy(title = "R&B 榜", subtitle = "", artwork = "https://example.org/cover.png"),
            Kugou.webChartEntries(html).single())
    }

    @Test
    fun kugouReadsShortPagesUntilTheTotalAndPreservesPlaybackMetadata() {
        val hash = "A".repeat(32)
        val first = JSONObject("""{"status":1,"data":{"total":2,"songlist":[{
            "album_audio_id":123,"album_id":45,"songname":"第一首","authors":[{"author_name":"甲"},{"name":"乙"}],
            "audio_info":{"hash_128":"$hash","duration":900},
            "album_info":{"album_name":"专辑","sizable_cover":"http://example.org/{size}/cover.jpg"}
        }]}}""")
        val second = JSONObject("""{"status":1,"data":{"total":2,"songlist":[{
            "FileName":"乙 - 第二首","Hash":"${"B".repeat(32)}","timeLen":210
        }]}}""")
        val pages = mutableListOf<Int>()
        val songs = Kugou.rankedTracks(loadPage = { page ->
            pages.add(page)
            listOf(first, second)[page - 1]
        }, loadWeb = { throw AssertionError("Complete chart should use only the API") })
        assertEquals(listOf(1, 2), pages)
        assertEquals(listOf("第一首", "第二首"), songs.map(Track::title))
        assertEquals(Track("kugou:${hash.lowercase()}", "第一首", "甲 / 乙", "专辑", "https://example.org/300/cover.jpg",
            900, mediaMid = "123", providerToken = "45", qualityHashes = mapOf("standard" to hash.lowercase()),
            artists = listOf(TrackArtist("甲"), TrackArtist("乙"))), songs.first())
        assertEquals(210000L, songs.last().duration)
    }

    @Test
    fun kugouStopsOnRepeatedPagesAndAppendsOnlyNewWebSongs() {
        val first = "A".repeat(32)
        val second = "B".repeat(32)
        val repeated = JSONObject("""{"status":1,"data":{"songlist":[{"hash":"$first","songname":"接口名称"}]}}""")
        val pages = mutableListOf<Int>()
        val webPages = mutableListOf<Int>()
        val songs = Kugou.rankedTracks(loadPage = { page ->
            pages.add(page)
            repeated
        }, loadWeb = { page ->
            webPages.add(page)
            val row = if (page == 1) """{"Hash":"$first","FileName":"歌手 - 重复歌曲"}"""
                else """{"Hash":"$second","FileName":"歌手 - 第二首 [Live]"}"""
            """<script>global.features = [$row]; otherData = [];</script>"""
        })
        assertEquals(listOf(1, 2), pages)
        assertEquals(listOf(1, 2, 3), webPages)
        assertEquals(listOf("接口名称", "第二首 [Live]"), songs.map(Track::title))
        assertEquals("歌手", songs.last().artist)
    }

    @Test
    fun kugouKeepsFetchedTracksWhenLaterRequestsFail() {
        val first = JSONObject("""{"status":1,"data":{"songlist":[{"hash":"${"A".repeat(32)}","songname":"已读取"}]}}""")
        val songs = Kugou.rankedTracks(loadPage = { if (it == 1) first else throw IOException() },
            loadWeb = { throw IOException() })
        assertEquals("已读取", songs.single().title)
        assertThrows(IOException::class.java) {
            Kugou.rankedTracks(loadPage = { throw IOException() }, loadWeb = { "<html>Unavailable</html>" })
        }
    }
}

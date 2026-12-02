package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KugouCatalogTest {
    @Test
    fun searchKeepsAuthorIdAndPublicPlaylistIdSeparate() {
        val artist = Kugou.searchEntry(JSONObject("""{"AuthorId":3520,"AuthorName":"<em>歌手</em>",
            "Avatar":"http://imge.kugou.com/stdmusic/{size}/abc.jpg"}"""), CatalogKind.Artists)
        assertEquals(3520L, artist?.id)
        assertEquals("歌手", artist?.title)
        assertEquals("https://imge.kugou.com/stdmusic/400/abc.jpg", artist?.artwork)

        val row = JSONObject("""{"specialid":6409645,"listid":287,"specialname":"歌单",
            "gid":"collection_3_2132029040_287_0","nickname":"作者"}""")
        val playlist = Kugou.searchEntry(row, CatalogKind.Playlists)
        assertEquals(6409645L, playlist?.id)
        assertEquals("collection_3_2132029040_287_0", playlist?.remoteKey)
        assertNull(Kugou.searchEntry(row.put("gid", "/unrelated/path"), CatalogKind.Playlists)?.remoteKey)
    }

    @Test
    fun albumSearchKeepsDifferentIdsForAlbumsWithTheSameTitle() {
        val song = Track("kugou:sample", "歌", "歌手", album = "专辑", providerToken = "12")
        val results = Kugou.albumsFrom(listOf(song, song, song.copy(providerToken = "13"), song.copy(providerToken = "0")))
        assertEquals(listOf(12L, 13L), results.map(CatalogEntry::id))
    }

    @Test
    fun songSearchReadsCapitalizedDurationInSeconds() {
        val row = JSONObject("""{"FileHash":"${"b".repeat(32)}","SongName":"歌曲","Duration":1200}""")
        assertEquals(1_200_000L, Kugou.track(row)?.duration)
    }

    @Test
    fun publicPlaylistRowsSplitArtistAndSongAndReadTheirDuration() {
        val row = JSONObject("""{"hash":"${"a".repeat(32)}","name":"歌手 - 歌曲",
            "timelen":258142,"singerinfo":[{"name":"歌手"}]}""")
        val track = requireNotNull(Kugou.track(row))
        assertEquals("歌曲", track.title)
        assertEquals("歌手", track.artist)
        assertEquals(258_142L, track.duration)
    }

    @Test
    fun albumDetailReadsOnlyRowsThatBelongToTheRequestedAlbum() {
        val hash = "c".repeat(32)
        val rows = JSONArray("""[
            {"base":{"album_id":12,"audio_name":"歌","author_name":"歌手","album_audio_id":37},
            "audio_info":{"hash_128":"$hash","duration":215000},"album_info":{"album_name":"专辑"}},
            {"base":{"album_id":13,"audio_name":"其他专辑"},"audio_info":{"hash_128":"$hash"}}
        ]""")
        val track = Kugou.albumTracks(rows, 12L).single()
        assertEquals("kugou:$hash", track.id)
        assertEquals("歌", track.title)
        assertEquals("37", track.mediaMid)
        assertEquals("12", track.providerToken)
        assertEquals(215_000L, track.duration)
    }
}

package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProviderParityTest {
    @Test
    fun validatesTheOriginalLoginTransferAndNormalizesLegacyQqAliases() {
        val login = """{"format":"coda-login","version":1,"accounts":[
          {"id":"netease:17","provider":"netease","userID":"17","nickname":"甲","credentials":{"MUSIC_U":"fixture+1=","__csrf":"fixture"}},
          {"id":"qq:42","provider":"qq","userID":"42","nickname":"乙","credentials":{"wxuin":"o00042","wxskey":"fixture+2=","encrypt_uin":"opaque"}}
        ]}"""
        val accounts = decodeLoginAccounts(login)
        assertEquals(setOf(MusicProvider.Netease, MusicProvider.QQ), accounts.map(ImportedMusicAccount::provider).toSet())
        assertEquals("fixture+1=", accounts.first().credentials["MUSIC_U"])
        assertEquals(QQCredential("42", "fixture+2=", 1, "opaque"), QQCredential.parse(accounts.last().credentials))
        assertThrows(IOException::class.java) { decodeLoginAccounts(login.replace("qq:42", "qq:43")) }
        assertThrows(IOException::class.java) { decodeLoginAccounts(login.replace("fixture+2=", "fixture;empty")) }
        assertThrows(IOException::class.java) { decodeLoginAccounts(login.replace("\"version\":1", "\"version\":2")) }
    }

    @Test
    fun membershipKeepsTheHighestCurrentTier() {
        val now = 1_700_000_000_000L
        val netease = JSONObject("""{"code":200,"data":{"redplus":{"expireTime":1699000000000},"associator":{"expireTime":1701000000},"musicPackage":{"expireTime":1900000000}}}""")
        val qq = JSONObject("""{"identity":{"HugeVip":1,"HugeVipEnd":"20230101","LMFlag":1,"LMEnd":"20300101","vip":1}}""")
        assertEquals("黑胶VIP", AccountMembership.neteaseStatus(netease, now))
        assertEquals("豪华绿钻", AccountMembership.qqStatus(qq, now))
        assertEquals("非会员", AccountMembership.qqStatus(JSONObject("""{"identity":{"vip":0}}"""), now))
        assertEquals("会员状态未知", AccountMembership.qqStatus(JSONObject(), now))
    }

    @Test
    fun paginationPreservesFirstResultAndStopsAtARepeatedPage() {
        val first = Track("qq:first", "一", "歌手", mediaMid = "file", providerSongID = "21")
        val second = Track("qq:second", "二", "歌手", providerSongID = "22")
        val initial = CatalogResults(tracks = listOf(first), nextOffset = 2)
        val combined = initial.append(CatalogResults(tracks = listOf(first.copy(mediaMid = null), second), nextOffset = 3))
        assertEquals(listOf(first, second), combined.tracks)
        assertEquals(3, combined.nextOffset)
        assertNull(combined.append(CatalogResults(tracks = listOf(second), nextOffset = 4)).nextOffset)
    }

    @Test
    fun keepsOriginalQqChartMovementAndNotJustListOrder() {
        val response = JSONObject("""{
          "data":{"song":[
            {"songId":7,"rank":1,"rankType":1,"rankValue":"4"},
            {"songId":8,"rank":5,"rankType":2,"rankValue":"2"},
            {"songId":9,"rank":6,"rankType":4},
            {"songId":10,"rank":7,"rankType":6,"rankValue":"35%"}]},
          "songInfoList":[{"id":7,"mid":"first","name":"一"},{"id":8,"mid":"second","name":"二"},
            {"id":9,"mid":"new","name":"三"},{"id":10,"mid":"growth","name":"四"}]
        }""")
        val chart = QQMusic.rankedDetails(response)
        assertEquals(listOf(ChartRank(1, 5), ChartRank(5, 3), ChartRank(6, 0), ChartRank(7, growth = 35.0)),
            chart.tracks.map { chart.ranks[it.id] })
    }

    @Test
    fun opensRelatedPlaylistsAndRestoresTheOriginalTabAndCollection() {
        val album = CatalogEntry(32, "专辑", "", null, CatalogKind.Albums, MusicProvider.QQ)
        val playlist = CatalogEntry(18, "相关歌单", "", null, CatalogKind.Playlists, MusicProvider.QQ)
        val origin = PhoneDestination(PhoneTab.Explore, collection = album)
        val related = PhoneDestination(PhoneTab.Explore, qqSong = QQSongDestination("song", 38, origin))
        val detail = related.openRelated(playlist)
        assertEquals(origin.depth + 2, detail.depth)
        assertTrue(origin.collectionStateKey in detail.collectionStateKeys)
        assertEquals(related, detail.parent())
        assertEquals(origin, detail.parent().parent())
    }

    @Test
    fun parsesOnlyPlayableHomeBlocksAndKeepsRegionalSources() {
        val home = JSONObject("""{"data":{"blocks":[
          {"blockCode":"UNRELATED","creatives":[{"resources":[{"resourceType":"song","resourceExtInfo":{"song":{"id":13,"name":"忽略"}}}]}]},
          {"uiElement":{"mainTitle":{"title":"最近的热门歌曲"}},"creatives":[{"resources":[
            {"resourceType":"song","resourceExtInfo":{"songData":{"id":21,"name":"甲","dt":201000,"al":{"id":95}}}},
            {"resourceType":"song","valid":false,"resourceExtInfo":{"song":{"id":31,"name":"无效"}}}]}]},
          {"uiElement":{"subTitle":{"title":"分地区热门"}},"creatives":[{"resources":[
            {"resourceType":"song","resourceExtInfo":{"song":{"id":21,"name":"重复"}}},
            {"resourceType":"song","resourceExtInfo":{"song":{"id":22,"name":"乙"}}}]}]},
          {"blockCode":"HOMEPAGE_BLOCK_PLAYLIST_RCMD","creatives":[{"resources":[
            {"resourceType":"playlist","resourceId":"918","uiElement":{"mainTitle":{"title":"曲单"}}}]}]}
        ]}}""")
        val parsed = NeteaseDiscovery.parseHome(home)
        assertEquals(listOf("21", "22"), parsed.getValue(DiscoveryFeed.Regional).tracks.map(Track::id))
        assertEquals(95L, parsed.getValue(DiscoveryFeed.Regional).tracks.first().albumId)
        assertEquals(918L, parsed.getValue(DiscoveryFeed.Playlists).entries.single().id)
        assertFalse(DiscoveryFeed.Trending in parsed)
    }

    @Test
    fun roundRobinsLikedRecommendationsWithoutAlreadyLikedTracks() {
        fun track(id: Int) = Track(id.toString(), "歌曲 $id", "歌手")
        val groups = listOf(listOf(track(1), track(2), track(3)), listOf(track(4), track(2), track(5)))
        assertEquals(listOf("4", "2", "3", "5"), NeteaseDiscovery.interleave(groups, setOf("1")).map(Track::id))
        assertEquals(listOf("4", "2"), NeteaseDiscovery.interleave(groups, setOf("1"), limit = 2).map(Track::id))
    }

    @Test
    fun readsQqWebsiteFallbackWithEscapedNamesAndNestedData() {
        val html = """<script>window.__INITIAL_DATA__ = {"page":{"hotRecommend":[
            {"dissid":18,"dissname":"A \"quoted } name","imgurl":"//example.org/cover.jpg","listennum":90},
            {"dissid":18,"dissname":"duplicate"},
            {"dissid":0,"dissname":"invalid"}
        ]}}; run();</script>"""
        val entry = QQDiscovery.parseWebsitePlaylists(html).single()
        assertEquals(18L, entry.id)
        assertEquals("A \"quoted } name", entry.title)
        assertEquals("https://example.org/cover.jpg", entry.artwork)
        assertEquals(90L, entry.playCount)
    }

    @Test
    fun detectsRealFlacSpecificationsAndKeepsEstimatedBitrates() {
        fun streamInfo(rate: Int, depth: Int) = ByteArray(42).apply {
            "fLaC".toByteArray().copyInto(this)
            this[18] = (rate ushr 12).toByte()
            this[19] = (rate ushr 4).toByte()
            this[20] = ((rate shl 4) or ((depth - 1) ushr 4)).toByte()
            this[21] = ((depth - 1) shl 4).toByte()
        }
        assertEquals(AudioQuality.Lossless, AudioHeader.tier(streamInfo(44_100, 16), "audio/flac"))
        assertEquals(AudioQuality.HiRes, AudioHeader.tier(streamInfo(48_000, 24), "audio/flac"))
        assertEquals(AudioQuality.HiRes, AudioHeader.tier(streamInfo(96_000, 16), null))
        assertNull(AudioHeader.tier("<html>not audio</html>".toByteArray(), "text/html"))
        val options = Netease.parseQualityOptions(JSONObject("""{"dt":200000,"l":{"br":128000},"sq":{"size":30000000},"hr":{"br":0,"size":0}}"""))
        assertEquals(listOf(DetectedQuality(AudioQuality.Standard, 128000), DetectedQuality(AudioQuality.Lossless, 1200000, true)), options)
    }

    @Test
    fun retriesOnlyTheCorrespondingNeteaseCdnAndReservesOneGigabyte() {
        val origin = URI("https://m13.music.126.net/path%2Fencoded?x=a%2Bb")
        val twin = URI("https://m13c.music.126.net/path%2Fencoded?x=a%2Bb")
        assertEquals(twin, NeteaseCdn.failure(origin, UnknownHostException(), 1000))
        assertEquals(twin, NeteaseCdn.preferred(origin, 2000))
        assertEquals(origin, NeteaseCdn.preferred(origin, 602000))
        assertNull(NeteaseCdn.failure(origin, IOException("HTTP 403"), 603000))
        assertEquals(700_000_000L, StreamingAudioCache.automaticBytes(1_400_000_000L, 300_000_000L))
        assertEquals(30_000_000_000L, StreamingAudioCache.automaticBytes(600_000_000_000L, 0))
    }

    @Test
    fun matchesReferenceRsaChaChaAndNcblFraming() {
        val key = ByteArray(32) { it.toByte() }
        val uuid = ByteArray(16) { it.toByte() }
        val wrap = NeteasePlaybackLog.wrap(key)
        assertEquals("dda20437ce173c34273cb03bffb85db8f3ce53bc2f1334a752303d26890094af", wrap.hex())
        val nonce = ByteArray(12).apply { this[3] = 9; this[7] = 0x4a }
        assertEquals("10f1e7e4d13b5915500fdd1fa32071c4c7d1f4c733c068030422aa9ac3d46c4e" +
            "d2826446079faa0914c2d705d98b02a2b5129cd1de164eb9cbd083e8a2503c4e",
            NeteasePlaybackLog.chacha(ByteArray(64), key, nonce, 1).hex())
        val metadata = """{"MUSIC_U":"fixture-only"}""".toByteArray()
        val body = ByteArray(70_000) { (it * 29).toByte() }
        val packet = NeteasePlaybackLog.encode(metadata, body, key, uuid, 65535)
        assertEquals("NCBL", packet.copyOf(4).decodeToString())
        val header = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val headerLength = header.getShort(8).toInt() and 0xffff
        assertEquals(74 + metadata.size, headerLength)
        assertEquals(65537, header.getInt(62))
        assertEquals(packet.size - headerLength, header.getInt(66))
        val counter = ByteBuffer.wrap(uuid, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int ushr 2
        assertArrayEquals(metadata, NeteasePlaybackLog.chacha(packet.copyOfRange(74, headerLength), wrap, uuid.copyOf(12), counter))
        val compressed = ByteArrayOutputStream()
        var offset = headerLength
        var sequence = 65535
        while (offset < packet.size) {
            val size = header.getShort(offset).toInt() and 0xffff
            assertEquals(sequence++, header.getInt(offset + 2))
            val data = packet.copyOfRange(offset + 6, offset + 6 + size)
            compressed.write(NeteasePlaybackLog.chacha(data, key, uuid.copyOf(12), counter))
            offset += size + 6
        }
        val zstd = compressed.toByteArray()
        assertEquals("28b52ffda0", zstd.copyOf(5).hex())
        assertEquals(body.size, ByteBuffer.wrap(zstd).order(ByteOrder.LITTLE_ENDIAN).getInt(5))
        assertArrayEquals(body, zstd.copyOfRange(12, zstd.size))
    }

    @Test
    fun reportUsesCatalogIdActualQualityAndClampsElapsedTime() {
        val song = NeteasePlaybackLog.Song(142930, 22, 180, AudioQuality.Lossless, 0, 845)
        val body = NeteasePlaybackLog.record(song, NeteasePlaybackLog.Event.Finish, 999, false, 100_000, "").decodeToString()
        val parts = body.split('\u0001')
        val values = JSONObject(parts[2])
        assertEquals(listOf("100", "_pld"), parts.take(2))
        assertEquals("22", values.getString("sourceId"))
        assertEquals("lossless", values.getString("bitrate_level"))
        assertEquals(845, values.getInt("bitrate"))
        assertEquals(180, values.getInt("realtime"))
        assertEquals("interrupt", values.getString("end"))
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}

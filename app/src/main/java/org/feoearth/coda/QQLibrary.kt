// QQ library RPCs adapted from Coda v0.1.4. See ThirdPartyNotices/QQMusicProtocolReferences.md.
package org.feoearth.coda

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64

internal const val QQ_LIKED_PLAYLIST = -201L
internal data class QQCloudFile(val id: String, val name: String, val track: Track?)

internal class QQLibrary(saved: Map<String, String> = QQMusic.credentials) {
    private val original = QQCredential.parse(saved)
    private var session = saved
    private var libraryId = original?.encryptedId.orEmpty()

    private fun credential(): QQCredential = QQCredential.parse(session) ?: throw IOException("请先登录 QQ 音乐")

    private fun call(module: String, method: String, fields: Map<String, Any?>): JSONObject {
        checkAccount()
        val result = QQMusic.accountOperation(module, method, JSONObject(fields), session)
        checkAccount()
        return result
    }

    private fun checkAccount() {
        val current = QQMusic.credentials
        if (QQCredential.parse(current)?.id != original?.id) throw CancellationException("QQ 音乐账号已切换")
        session = current
    }

    private fun web(path: String, fields: Map<String, String>, referer: String = "https://y.qq.com/"): JSONObject {
        checkAccount()
        val reply = QQMusic.get("https://c.y.qq.com/$path", fields, QQMusic.cookie(session), referer)
        checkAccount()
        return reply
    }

    private fun encryptedID(): String {
        if (libraryId.isNotEmpty()) return libraryId
        libraryId = runCatching {
            web("rsc/fcgi-bin/fcg_get_profile_homepage.fcg",
                mapOf("cid" to "205360838", "ct" to "20", "userid" to "0", "reqfrom" to "1", "reqtype" to "0", "format" to "json"))
                .optJSONObject("data")?.optJSONObject("creator")?.string("encrypt_uin")
        }.getOrNull().orEmpty()
        return libraryId
    }

    fun profile(): Pair<String?, String?> {
        val account = credential()
        for (id in listOf(account.encryptedId, account.id).filter(String::isNotBlank).distinct()) {
            val base = runCatching {
                call("music.UnifiedHomepage.UnifiedHomepageSrv", "GetHomepageHeader", mapOf("uin" to id, "IsQueryTabDetail" to 0))
                    .optJSONObject("Info")?.optJSONObject("BaseInfo")
            }.getOrNull()
            val name = base?.string("Name") ?: continue
            return name to qqImage(base.string("BigAvatar", "Avatar"))
        }
        val info = runCatching {
            val comm = JSONObject().put("ct", 24).put("cv", 0).put("uin", account.albumOwner).put("format", "json")
            QQMusic.musicu("req_0", "music.UserInfo.userInfoServer", "GetLoginUserInfo", JSONObject(), comm,
                cookieHeader = account.cookie).optJSONObject("info")
        }.getOrNull()
        if (info?.string("nick", "nickname") != null) return info.string("nick", "nickname") to qqImage(info.string("logo", "headpic"))
        val home = runCatching { web("rsc/fcgi-bin/fcg_get_profile_homepage.fcg", mapOf(
            "cid" to "205360838", "userid" to account.id, "reqfrom" to "1", "format" to "json",
        )).optJSONObject("data")?.optJSONObject("creator") }.getOrNull()
        return home?.string("nick") to qqImage(home?.string("headpic", "logo"))
    }

    private fun ownedRows(): JSONArray = rows(call("music.musicasset.PlaylistBaseRead", "GetPlaylistByUin",
        mapOf("uin" to credential().id)), "v_playlist")

    fun playlists(): List<CatalogEntry> {
        val id = encryptedID()
        val items = mutableListOf<CatalogEntry>()
        if (id.isNotEmpty()) {
            items += ownedRows().objects().mapNotNull { playlistEntry(it, owned = true) }
            var offset = 0
            while (true) {
                val payload = call("music.musicasset.PlaylistFavRead", "CgiGetPlaylistFavInfo",
                    mapOf("uin" to id, "offset" to offset, "size" to 100))
                val rows = rows(payload, "v_list").objects()
                items += rows.mapNotNull { playlistEntry(it, owned = false) }
                offset += rows.size
                if (payload.optInt("hasmore") != 1) break
                if (rows.isEmpty() || offset >= 10_000) throw IOException("QQ 音乐收藏歌单分页未完成")
            }
        } else {
            items += runCatching { ownedRows().objects().mapNotNull { playlistEntry(it, owned = true) } }.getOrDefault(emptyList())
            val legacy = runCatching { QQMusic.legacyPlaylists(session) }
            items += legacy.getOrDefault(emptyList()).map { if (it.likedList) it.copy(id = QQ_LIKED_PLAYLIST, providerSource = 201) else it }
            for (order in 1..3) {
                if (order == 1 && items.any { it.owned && !it.likedList } || order == 2 && items.any { !it.owned }) continue
                val payload = runCatching { QQMusic.musicu("req_1", "music.musichallSong.PlayListDataServer", "GetUserPlaylist",
                    JSONObject().put("uin", credential().albumOwner).put("sin", 0).put("size", 200).put("order", order),
                    JSONObject().put("ct", 24).put("cv", 0).put("uin", credential().albumOwner).put("g_tk", QQLogin.hash5381(credential().key))
                        .put("platform", "yqq"), cookieHeader = QQMusic.cookie(session)) }.getOrNull()
                val rows = sequenceOf("playlist", "playlist_list", "disslist", "vecPlaylist", "cdlist")
                    .mapNotNull { payload?.optJSONArray(it) }.firstOrNull()
                items += rows.objects().mapNotNull { playlistEntry(it, owned = order != 2) }
            }
            if (items.isEmpty()) legacy.getOrThrow()
        }
        if (items.none { it.likedList }) items.add(0, likedEntry())
        return items.distinctBy(CatalogEntry::id).sortedWith(compareBy<CatalogEntry> { !it.likedList }.thenBy { it.title })
    }

    fun playlist(entry: CatalogEntry): CollectionDetails {
        if (entry.likedList || entry.id == QQ_LIKED_PLAYLIST) return CollectionDetails(likedSongs(), title = "我的喜欢")
        val encryptedID = if (entry.owned) encryptedID() else ""
        if (entry.owned && entry.providerSource in 1..199 && encryptedID.isNotEmpty()) {
            return CollectionDetails(ownedSongs(entry.id, entry.providerSource, encryptedID), title = entry.title,
                artwork = entry.artwork, trackCount = entry.trackCount)
        }
        return publicPlaylist(entry.id)
    }

    private fun ownedSongs(tid: Long, directory: Int, encrypted: String): List<Track> {
        val result = linkedMapOf<String, Track>()
        var offset = 0
        while (true) {
            val payload = call("music.srfDissInfo.DissInfo", "CgiGetDiss", mapOf("disstid" to tid, "dirid" to directory,
                "tag" to true, "song_begin" to offset, "song_num" to 100, "userinfo" to true, "orderlist" to true,
                "enc_host_uin" to encrypted))
            val items = rows(payload, "songlist")
            val before = result.size
            QQMusic.tracks(items).forEach { result.putIfAbsent(it.id, it) }
            offset += items.length()
            if (payload.optInt("hasmore") != 1) return result.values.toList()
            if (result.size == before || offset >= 20_000) throw IOException("QQ 音乐自建歌单分页未完成")
        }
    }

    private fun publicPlaylist(id: Long, loginUin: String = credentialOrGuest()): CollectionDetails {
        val result = linkedMapOf<String, Track>()
        var offset = 0
        var header: JSONObject? = null
        while (true) {
            val payload = web("qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg", mapOf(
                "type" to "1", "json" to "1", "utf8" to "1", "onlysong" to "0", "new_format" to "1",
                "disstid" to id.toString(), "loginUin" to loginUin, "hostUin" to "0", "format" to "json",
                "song_begin" to offset.toString(), "song_num" to "300", "platform" to "yqq.json", "needNewCode" to "0",
            ), "https://y.qq.com/n/yqq/playlist")
            val info = payload.optJSONArray("cdlist")?.optJSONObject(0) ?: throw IOException("QQ 音乐歌单详情响应不完整")
            if (header == null) header = info
            val items = rows(info, "songlist")
            val before = result.size
            QQMusic.tracks(items).forEach { result.putIfAbsent(it.id, it) }
            offset += items.length()
            val total = info.optInt("total_song_num", info.optInt("songnum", -1))
            if (items.length() == 0 || total >= 0 && offset >= total || total < 0 && items.length() < 300) break
            if (result.size == before || offset >= 20_000) throw IOException("QQ 音乐歌单分页未完成")
        }
        val info = requireNotNull(header)
        return CollectionDetails(result.values.toList(), title = info.string("dissname", "title"),
            subtitle = info.string("nickname", "hostname"), artwork = qqImage(info.string("logo", "picurl")),
            avatar = qqImage(info.optJSONObject("creator")?.string("headpic", "avatar")),
            trackCount = info.optInt("total_song_num", result.size), playCount = info.optLong("visitnum"))
    }

    fun likedSongs(): List<Track> {
        val account = credential()
        val encrypted = encryptedID()
        if (encrypted.isNotEmpty()) return ownedSongs(0, 201, encrypted)
        val identity = session["wxuin"] ?: account.id
        val gtk = QQLogin.hash5381(account.key)
        val legacy = runCatching { web("splcloud/fcgi-bin/fcg_musiclist_getmyfav.fcg", mapOf(
            "dirid" to "201", "dirinfo" to "1", "g_tk" to gtk.toString(), "format" to "json", "utf8" to "1",
        )) }.getOrNull()
        val directory = legacy?.optJSONObject("data") ?: legacy
        val map = directory?.optJSONObject("map")?.string("201") ?: directory?.string("map")
        if (map?.toLongOrNull() != null) {
            val music = runCatching { publicPlaylist(map.toLong(), loginUin = "0").tracks }.getOrNull()
            if (!music.isNullOrEmpty() && music.size < 300) return music
        }
        val result = linkedMapOf<String, Track>()
        var offset = 0
        while (true) {
            val params = JSONObject().put("new_format", 1).put("disstid", 201).put("dirid", 201)
                .put("song_begin", offset).put("song_num", 300).put("enc_host_uin", identity).put("onlysonglist", 0).put("userinfo", 1)
            val comm = JSONObject().put("ct", 24).put("cv", 0).put("uin", identity).put("g_tk", gtk).put("platform", "yqq")
            val response = QQMusic.musicu("req_1", "music.srfDissInfo.DissInfo", "CgiGetDiss", params, comm, cookieHeader = QQMusic.cookie(session))
            checkAccount()
            val items = response.optJSONArray("songlist") ?: response.optJSONObject("data")?.optJSONArray("songlist")
                ?: directory?.optJSONArray("songlist") ?: throw IOException("QQ 音乐喜欢列表响应不完整")
            val before = result.size
            QQMusic.tracks(items).forEach { result.putIfAbsent(it.id, it) }
            offset += items.length()
            if (items.length() < 300) return result.values.toList()
            if (result.size == before || offset >= 20_000) throw IOException("QQ 音乐喜欢列表分页未完成")
        }
    }

    suspend fun create(name: String, isPrivate: Boolean) {
        val title = validateName(name)
        val params = mutableMapOf<String, Any>("dirName" to title)
        if (isPrivate) params["dirShow"] = 2
        val reply = call("music.musicasset.PlaylistBaseWrite", "AddPlaylist", params)
        checkResult(reply, "retCode")
        val result = reply.optJSONObject("result") ?: throw unconfirmed()
        val id = result.optLong("tid")
        val directory = result.optInt("dirId")
        if (id <= 0 || directory !in 1..199) throw unconfirmed()
        confirm {
            ownedRows().objects().any { it.optLong("tid") == id && it.optInt("dirId") == directory &&
                it.optInt("dirType") == 0 && (!isPrivate || it.optInt("dirShow") == 2) }
        }
    }

    suspend fun delete(id: Long) {
        val dir = ownedDirectory(id)
        val reply = call("music.musicasset.PlaylistBaseWrite", "DelPlaylist", mapOf("dirId" to dir))
        checkResult(reply, "retCode")
        val result = reply.optJSONObject("result") ?: throw unconfirmed()
        if (result.optLong("tid") != id || result.optInt("dirId") != dir || result.optInt("updateTime", -1) != 0) throw unconfirmed()
        confirm { ownedRows().objects().none { it.optLong("tid") == id || it.optInt("dirId") == dir } }
    }

    suspend fun rename(id: Long, name: String) {
        val title = validateName(name)
        val dir = ownedDirectory(id)
        fun metadata() = call("music.srfDissInfo.aiDissInfo", "uniform_get_Dissinfo",
            mapOf("dirid" to dir, "optype" to 3, "tag" to 1, "userinfo" to 0, "pic_dpi" to 300))
            .optJSONObject("dirinfo")?.let {
                val tags = rows(it, "tag").objects().map { tag -> tag.optInt("id").takeIf { value -> value > 0 } ?: throw unconfirmed() }
                val visibility = it.optInt("dir_show")
                if (it.optInt("dirid") != dir || it.optString("picurl2").isNotEmpty() || visibility !in 1..2 || tags.size > 3) throw unconfirmed()
                PlaylistMetadata(it.getString("title"), it.getString("desc"), it.getString("picurl"), tags, visibility)
            } ?: throw unconfirmed()
        val old = metadata()
        if (old.title == title) return
        val reply = call("music.musicasset.PlaylistBaseWrite", "EditPlaylist", mapOf("dirId" to dir, "mask" to 95,
            "dirNewName" to title, "dirNewDesc" to old.description, "dirNewPicUrl" to old.cover, "dirNewPicUrl2" to "",
            "dirNewtaglist" to old.tags.joinToString(","), "dirShow" to old.visibility))
        checkResult(reply, "retCode")
        val result = reply.optJSONObject("result") ?: throw unconfirmed()
        if (result.optLong("tid") != id || result.optInt("dirId") != dir) throw unconfirmed()
        confirm { metadata() == old.copy(title = title) }
    }

    private data class PlaylistMetadata(val title: String, val description: String, val cover: String, val tags: List<Int>, val visibility: Int)

    suspend fun updateSongs(id: Long, track: Track, add: Boolean) {
        val directory = ownedDirectory(id)
        val song = track.providerSongID?.toLongOrNull()?.takeIf { it > 0 } ?: songId(track)
        val reply = writeSong(directory, song, add)
        if (reply.optInt("dirId", -1) == directory && reply.optLong("tid", -1) == id) return
        val encrypted = encryptedID()
        if (reply.optInt("dirId", -1) != 0 || reply.optLong("tid", -1) != 0L || encrypted.isEmpty()) throw unconfirmed()
        confirm { ownedSongs(id, directory, encrypted).any { it.providerSongID == song.toString() } == add }
    }

    private fun ownedDirectory(id: Long): Int {
        val item = ownedRows().objects().singleOrNull { it.optLong("tid") == id && it.optInt("dirType") == 0 }
        return item?.optInt("dirId")?.takeIf { it in 1..199 } ?: throw IOException("只能编辑当前账号的自建歌单")
    }

    suspend fun like(track: Track, target: Boolean) {
        val song = songId(track)
        val mid = track.id.removePrefix("qq:")
        mutate(target, { fan("Song", "IsSongFanByMid", mid, mapOf("v_songMid" to listOf(mid))) }) {
            val result = writeSong(201, song, target)
            val dir = result.optInt("dirId", -1)
            val tid = result.optLong("tid", -1)
            if (!(dir == 201 && tid > 0 || dir == 0 && tid == 0L)) throw unconfirmed()
        }
    }

    private fun writeSong(directory: Int, id: Long, add: Boolean): JSONObject {
        val data = call("music.musicasset.PlaylistDetailWrite", if (add) "AddSonglist" else "DelSonglist",
            mapOf("dirId" to directory, "v_songInfo" to listOf(mapOf("songId" to id, "songType" to 0))))
        checkResult(data, "retCode")
        return data.optJSONObject("result") ?: throw unconfirmed()
    }

    private fun songId(track: Track): Long {
        val mid = track.id.removePrefix("qq:")
        val payload = call("music.pf_song_detail_svr", "get_song_detail_yqq", mapOf("song_type" to 0, "song_mid" to mid))
        val info = payload.optJSONObject("track_info")
        return info?.optLong("id")?.takeIf { info.string("mid") == mid && it > 0 &&
            (track.providerSongID == null || track.providerSongID == it.toString()) }
            ?: throw IOException("无法确认 QQ 音乐歌曲编号")
    }

    suspend fun setSubscription(entry: CatalogEntry, target: Boolean) {
        val account = credential()
        when (entry.kind) {
            CatalogKind.Playlists -> mutate(target, { fan("Playlist", "IsPlaylistFan", entry.id.toString(), mapOf("v_tid" to listOf(entry.id))) }) {
                val data = call("music.musicasset.PlaylistFavWrite", if (target) "FavPlaylist" else "CancelFavPlaylist",
                    mapOf("uin" to account.id, "v_playlistId" to listOf(entry.id)))
                checkResult(data, "result", "v_failedPlaylistId")
            }
            CatalogKind.Albums -> {
                val mid = requireNotNull(entry.remoteKey)
                mutate(target, { fan("Album", "IsAlbumFan", mid, mapOf("uin" to account.albumOwner, "v_albumMid" to listOf(mid))) }) {
                    val data = call("music.musicasset.AlbumFavWrite", if (target) "FavAlbum" else "CancelFavAlbum",
                        mapOf("uin" to account.id, "v_albumMid" to listOf(mid)))
                    checkResult(data, "result", "v_failedAlbumId", "v_failedAlbumMid")
                }
            }
            CatalogKind.Artists -> {
                val mid = requireNotNull(entry.remoteKey)
                val singer = JSONObject().put("userid", mid).put("usertype", 1)
                mutate(target, {
                    val state = artist("cgi_qry_concern_status", JSONObject().put("vec_userinfo", JSONArray().put(singer))
                        .put("opertype", 5).put("encrypt_singerid", 1)).getJSONObject("map_singer_status")
                    state.optBoolean(mid) || state.optInt(mid) != 0
                }) {
                    artist("cgi_concern_user_v2", JSONObject().put("opertype", if (target) 0 else 1)
                        .put("source", 0).put("userinfo", singer).put("encrypt_singerid", 1))
                }
            }
            CatalogKind.Songs -> throw IOException("请选择歌单、歌手或专辑")
        }
    }

    private fun artist(method: String, params: JSONObject): JSONObject {
        checkAccount()
        return QQCollectionTransport.artist(method, params, credential()).also { checkAccount() }
    }

    fun subscriptions(kind: CatalogKind): List<CatalogEntry> {
        val result = linkedMapOf<String, CatalogEntry>()
        var offset = 0
        val encrypted = if (kind == CatalogKind.Artists) encryptedID() else ""
        repeat(100) {
            val data = if (kind == CatalogKind.Albums) web("fav/fcgi-bin/fcg_get_profile_order_asset.fcg",
                mapOf("ct" to "20", "cid" to "205360956", "userid" to credential().id, "reqtype" to "2",
                    "sin" to offset.toString(), "ein" to (offset + 99).toString(), "format" to "json"))
                .optJSONObject("data") ?: throw IOException("QQ 音乐收藏专辑响应不完整")
            else call("music.concern.RelationList", "GetFollowSingerList", mapOf("HostUin" to encrypted, "From" to offset, "Size" to 100))
            val list = rows(data, if (kind == CatalogKind.Albums) "albumlist" else "List")
            val before = result.size
            for (row in list.objects()) {
                val mid = row.string("MID", "albummid", "albumMid", "mid") ?: continue
                val title = row.string("Name", "albumname", "albumName", "title", "name") ?: continue
                val artist = (row.optJSONArray("singers") ?: row.optJSONArray("singer")).objects()
                    .mapNotNull { it.string("name", "singername") }.joinToString(" / ").ifEmpty { row.string("singername").orEmpty() }
                val photoPrefix = if (kind == CatalogKind.Albums) "T002" else "T001"
                result.putIfAbsent(mid, CatalogEntry(mid.hashCode().toLong(), title, artist,
                    "https://y.gtimg.cn/music/photo_new/" + photoPrefix + "R500x500M000$mid.jpg", kind, MusicProvider.QQ,
                    remoteKey = mid, trackCount = row.optInt("songnum")))
            }
            offset += list.length()
            val more = if (kind == CatalogKind.Albums) data.optInt("has_more") == 1 || offset < data.optInt("totalalbum")
                else data.optInt("HasMore") == 1
            if (!more) return result.values.toList()
            if (result.size == before) throw IOException("QQ 音乐收藏分页重复")
        }
        throw IOException("QQ 音乐收藏分页未完成")
    }

    fun listeningRank(type: Int): List<ListeningEntry> {
        val data = call("music.individuation.ListenReportSvr", "GetRank", mapOf("type" to type, "uin" to "", "version" to "v2", "token" to ""))
        return data.optJSONArray("rank").objects().mapNotNull { row ->
            val track = QQMusic.tracks(JSONArray().put(row.optJSONObject("track"))).firstOrNull() ?: return@mapNotNull null
            ListeningEntry(track, row.optInt("listenCnt").coerceAtLeast(0))
        }
    }

    fun cloud(): List<QQCloudFile> {
        val result = linkedMapOf<String, QQCloudFile>()
        for (page in 1..10) {
            val data = call("music.WeiyunMusic.WeiyunMusicRead", "GetMatchAudio",
                mapOf("uin" to credential().id, "file_id" to "", "page_no" to page, "page_size" to 2000))
            val before = result.size
            data.optJSONArray("info_list").objects().forEachIndexed { index, row ->
                val id = row.string("file_id") ?: "$page:$index"
                val fileName = row.string("filename").orEmpty()
                val title = runCatching { Base64.getDecoder().decode(fileName).toString(Charsets.UTF_8) }.getOrNull()
                    ?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) && '\uFFFD' !in it } ?: fileName
                val track = QQMusic.tracks(JSONArray().put(row.optJSONObject("song_info"))).firstOrNull()
                    ?.copy(privateCloud = true, cloudAccount = original?.id)
                result.putIfAbsent(id, QQCloudFile(id, title.ifEmpty { track?.title.orEmpty() }, track.takeUnless { row.optInt("matched") == 2 }))
            }
            if (data.optInt("has_more") != 1) break
            if (result.size == before) throw IOException("QQ 音乐云盘分页重复")
        }
        return result.values.toList()
    }

    private fun fan(kind: String, method: String, id: String, params: Map<String, Any>): Boolean {
        val state = call("music.musicasset." + kind + "FavRead", method, params).optJSONObject("m_fan")?.opt(id)
        return state as? Boolean ?: throw IOException("QQ 音乐收藏状态响应不完整")
    }

    private suspend fun mutate(target: Boolean, state: () -> Boolean, write: () -> Unit) {
        if (state() == target) return
        try { write() } catch (error: IOException) {
            if (error is QQServiceError) throw error
            confirm { state() == target }
            return
        }
        confirm { state() == target }
    }

    private suspend fun confirm(state: () -> Boolean) {
        for (pause in listOf(0L, 250L, 750L)) {
            if (pause > 0) delay(pause)
            try { if (state()) return } catch (error: IOException) { if (pause == 750L) throw error }
        }
        throw unconfirmed()
    }

    private fun checkResult(data: JSONObject, key: String, vararg failed: String) {
        val code = data.string(key)?.toIntOrNull() ?: throw unconfirmed()
        if (code != 0) throw QQServiceError(code, "修改收藏")
        if (failed.any { rows(data, it).length() > 0 }) throw IOException("QQ 音乐拒绝修改该收藏")
    }

    private fun credentialOrGuest() = original?.id ?: "0"

    companion object {
        fun likedEntry(count: Int = 0) = CatalogEntry(QQ_LIKED_PLAYLIST, "我的喜欢", "",
            "https://y.gtimg.cn/mediastyle/global/img/cover_like.png", CatalogKind.Playlists, MusicProvider.QQ,
            providerSource = 201, owned = true, likedList = true, trackCount = count)

        fun playlistEntry(row: JSONObject, owned: Boolean = false): CatalogEntry? {
            val title = row.string("dirName", "diss_name", "dissname", "name", "title", "dissName") ?: return null
            val directory = row.string("dirid", "dirId")?.toIntOrNull() ?: 0
            val count = row.string("songNum", "song_cnt", "songnum", "total_song_num", "song_count")?.toIntOrNull() ?: 0
            if (owned && (directory == 201 || directory == 0 && title in setOf("我喜欢", "我的喜欢", "喜欢的音乐"))) return likedEntry(count)
            val id = row.string("dissid", "diss_id", "dissId", "tid", "id")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            if ((title + row.optString("hostname")).let { it.contains("qzone", true) || it.contains("空间") || it.contains("背景音乐") }) return null
            val art = qqImage(row.string("diss_cover", "dir_pic_url", "logo", "albumPicUrl", "bigpicUrl", "picUrl", "picurl",
                "pic_url", "cover", "cover_url", "headurl", "imgurl"))
            return CatalogEntry(id, title, row.string("creator", "nickname", "hostname").orEmpty(), art,
                CatalogKind.Playlists, MusicProvider.QQ, providerSource = directory, owned = owned, trackCount = count,
                playCount = row.optLong("listen_num", row.optLong("listennum", row.optLong("visitnum"))))
        }

        fun qqImage(raw: String?): String? {
            val value = raw?.trim()?.replaceFirst("http://", "https://")?.let { if (it.startsWith("//")) "https:$it" else it }
            return value?.takeIf { it.startsWith("https://") }
        }

        private fun rows(value: JSONObject, key: String): JSONArray =
            value.optJSONArray(key) ?: throw IOException("QQ 音乐响应缺少 $key")

        private fun validateName(name: String): String = name.trim().takeIf {
            it.codePointCount(0, it.length) in 1..20 && it.none(Char::isISOControl)
        } ?: throw IOException("QQ 音乐歌单名称应为 1 至 20 个字符")

        private fun unconfirmed() = IOException("QQ 音乐尚未确认变更，请刷新后查看")
    }
}

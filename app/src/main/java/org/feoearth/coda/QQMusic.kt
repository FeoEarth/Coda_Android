// SPDX-License-Identifier: AGPL-3.0-or-later
// Search, lyric and anonymous vkey wire formats adapted from Coda's QQMusicAPI.swift.
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Base64

internal object QQMusic {
    private const val PLAYER = "https://y.qq.com/portal/player.html"
    private const val CHART_SIZE = 100
    private val midFormat = Regex("[A-Za-z0-9]{1,32}")
    private val guid = (1_000_000_000L..9_999_999_999L).random().toString()

    @Volatile var credentials: Map<String, String> = emptyMap()

    fun searchKeywords(query: String): List<String> {
        val hot = query.isBlank()
        val response = if (hot) {
            publicOperation("music.musicsearch.HotkeyService", "GetHotkeyForQQMusicMobile", JSONObject())
        } else {
            publicOperation("music.smartboxCgi.SmartBoxCgi", "GetSmartBoxResult", JSONObject()
                .put("search_id", searchID()).put("query", query).put("num_per_page", 0).put("page_idx", 0))
        }
        return SearchKeywords.qq(response, hot)
    }

    private fun searchID() = (100_000_000_000_000_000L..999_999_999_999_999_999L).random().toString()

    private fun publicOperation(module: String, method: String, params: JSONObject): JSONObject {
        val comm = JSONObject().put("ct", 24).put("cv", 0).put("uin", 0).put("g_tk", 5381).put("platform", "yqq")
        return musicu("req_1", module, method, params, comm)
    }

    private fun musicu(
        key: String, module: String, method: String, params: JSONObject, comm: JSONObject,
        agent: String = "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)",
        cookieHeader: String = "uin=0; qqmusic_fromtag=66",
    ): JSONObject {
        val payload = JSONObject().put("comm", comm)
            .put(key, JSONObject().put("module", module).put("method", method).put("param", params))
        val connection = URI("https://u.y.qq.com/cgi-bin/musicu.fcg").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Referer", "https://y.qq.com/")
            connection.setRequestProperty("User-Agent", agent)
            connection.setRequestProperty("Cookie", cookieHeader)
            val bytes = payload.toString().toByteArray()
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status != 200) throw IOException("QQ 音乐请求失败（HTTP $status）")
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val block = response.optJSONObject(key) ?: throw IOException("QQ 音乐返回的数据不完整")
            val data = block.optJSONObject("data") ?: throw IOException("QQ 音乐返回的数据不完整")
            val code = listOf(response.optInt("code"), block.optInt("code"), data.optInt("retCode")).firstOrNull { it != 0 }
            if (code != null) throw IOException("QQ 音乐当前不可用（$code）")
            return data
        } finally {
            connection.disconnect()
        }
    }

    fun search(keyword: String): List<Track> {
        val response = get("https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp",
            mapOf("format" to "json", "w" to keyword, "n" to "30", "p" to "1", "t" to "0"))
        val songs = response.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
        return tracks(songs)
    }

    fun searchCatalog(keyword: String, kind: CatalogKind): CatalogResults {
        if (kind == CatalogKind.Songs) return CatalogResults(tracks = search(keyword))
        val (type, field) = when (kind) {
            CatalogKind.Artists -> 1 to "singer"
            CatalogKind.Albums -> 2 to "item_album"
            CatalogKind.Playlists -> 3 to "item_songlist"
            CatalogKind.Songs -> error("Song searches use the song endpoint")
        }
        val comm = JSONObject().put("ct", 11).put("cv", "1003006").put("v", "1003006")
            .put("tmeAppID", "qqmusiclight").put("nettype", "NETWORK_WIFI").put("udid", "0").put("uid", "0")
        val searchID = searchID()
        val entries = mutableListOf<CatalogEntry>()
        var page = 1
        repeat(2) {
            val params = JSONObject().put("search_id", searchID).put("remoteplace", "search.android.keyboard")
                .put("query", keyword).put("search_type", type).put("num_per_page", 20).put("page_num", page)
                .put("highlight", 0).put("nqc_flag", 0).put("page_id", 1).put("grp", 1)
            val data = try {
                musicu("req_0", "music.search.SearchCgiService", "DoSearchForQQMusicLite", params, comm,
                    agent = "okhttp/3.14.9", cookieHeader = "tmeLoginType=-1")
            } catch (error: IOException) {
                if (entries.isEmpty()) throw error
                return@repeat
            }
            val body = data.optJSONObject("body") ?: throw IOException("QQ 音乐分类搜索响应不完整")
            val rows = body.optJSONArray(field).objects()
            entries += rows.mapNotNull { catalogEntry(it, kind) }
            val nextPage = data.optJSONObject("meta")?.optInt("nextpage") ?: 0
            if (rows.isEmpty() || nextPage <= page) return CatalogResults(entries = distinctCatalog(entries))
            page = nextPage
        }
        return CatalogResults(entries = distinctCatalog(entries))
    }

    private fun distinctCatalog(entries: List<CatalogEntry>) = entries.distinctBy { it.remoteKey ?: it.id.toString() }

    internal fun catalogEntry(row: JSONObject, kind: CatalogKind): CatalogEntry? {
        if (kind == CatalogKind.Playlists) {
            val id = row.string("dissid", "diss_id", "dissId", "tid", "id")?.toLongOrNull()?.takeIf { it > 0 }
                ?: return null
            val title = row.string("diss_name", "dissname", "name", "title", "dissName") ?: return null
            val creator = row.optJSONObject("creator")?.string("name", "nick") ?: row.string("creator_name", "nickname").orEmpty()
            return CatalogEntry(id, title, creator, photo(row.string("diss_cover", "logo", "picurl", "pic_url", "cover")),
                kind, MusicProvider.QQ)
        }
        val artist = kind == CatalogKind.Artists
        val mid = if (artist) row.string("singerMID", "singerMid", "mid")
        else row.string("albummid", "albumMid", "albumMID", "mid")
        if (mid == null || !midFormat.matches(mid)) return null
        val title = (if (artist) row.string("singerName", "name", "title") else row.string("albumName", "albumname", "name"))
            ?: return null
        val id = row.string(if (artist) "singerID" else "albumID", "id")?.toLongOrNull()?.takeIf { it > 0 }
            ?: (mid.fold(1L) { key, char -> key * 37L + char.code } and Long.MAX_VALUE)
        val photoCode = if (artist) "T001" else "T002"
        val artwork = photo(row.string("singerPic", "pic", "albumPicUrl"))
            ?: "https://y.gtimg.cn/music/photo_new/${photoCode}R300x300M000$mid.jpg"
        val subtitle = row.optJSONArray("singer").objects().mapNotNull { it.string("name") }
            .joinToString(" / ").ifBlank {
                row.string("singerName").takeUnless { artist }
                    ?: (row.opt("singer") as? String)?.trim().orEmpty()
            }
        return CatalogEntry(id, title, subtitle, artwork, kind, MusicProvider.QQ, remoteKey = mid,
            trackCount = row.string("totalNum", "songnum", "songNum")?.toIntOrNull() ?: 0,
            releaseType = row.string("albumType"))
    }

    private fun photo(value: String?): String? {
        val url = value ?: return null
        return parseHttps(if (url.startsWith("//")) "https:$url" else url.replaceFirst("http://", "https://"))
            ?.toASCIIString()
    }

    fun charts(): List<CatalogEntry> = chartEntries(get("https://c.y.qq.com/v8/fcg-bin/fcg_myqq_toplist.fcg",
        mapOf("format" to "json")))

    internal fun chartEntries(response: JSONObject): List<CatalogEntry> {
        val list = (response.optJSONObject("data") ?: response).optJSONArray("topList")
            ?: throw IOException("QQ 音乐排行榜列表格式异常")
        return list.objects().mapNotNull { item ->
            val id = item.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            val title = item.string("topTitle", "title") ?: return@mapNotNull null
            if (id == 201L || id == 75L || title.contains("MV", ignoreCase = true) ||
                title.contains("有声") || title.contains("电台")) return@mapNotNull null
            val subtitle = item.string("subTitle") ?: item.optJSONArray("songList").objects()
                .mapNotNull { it.string("songname") }.take(3).joinToString(" · ")
            val cover = item.string("picUrl")?.replaceFirst("http://", "https://")?.let(::parseHttps)
            CatalogEntry(id, title, subtitle, cover?.toASCIIString(), CatalogKind.Playlists, MusicProvider.QQ, isChart = true)
        }.distinctBy(CatalogEntry::id)
    }

    private fun chartSongs(id: Long): List<Track> {
        val params = JSONObject().put("topid", id).put("offset", 0).put("num", CHART_SIZE)
        val request = JSONObject().put("comm", JSONObject().put("ct", 24).put("cv", 0).put("format", "json"))
            .put("req_0", JSONObject().put("module", "musicToplist.ToplistInfoServer").put("method", "GetDetail").put("param", params))
        val songs = try {
            val reply = get("https://u.y.qq.com/cgi-bin/musicu.fcg", mapOf("format" to "json", "data" to request.toString()))
            val block = reply.getJSONObject("req_0")
            if (block.optInt("code") != 0) throw IOException("QQ 音乐排行榜读取失败")
            rankedTracks(block.getJSONObject("data"))
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isNotEmpty()) return songs

        return legacyRankedTracks { offset, pageSize ->
            get("https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg", mapOf(
                "format" to "json", "page" to "detail", "type" to "top", "topid" to id.toString(),
                "song_begin" to offset.toString(), "song_num" to pageSize.toString(),
            ))
        }
    }

    internal fun legacyRankedTracks(loadPage: (offset: Int, pageSize: Int) -> JSONObject): List<Track> {
        val result = linkedMapOf<String, Track>()
        var offset = 0
        while (offset < CHART_SIZE) {
            val pageSize = minOf(50, CHART_SIZE - offset)
            val page = try {
                loadPage(offset, pageSize)
            } catch (error: Exception) {
                if (result.isEmpty()) throw error
                break
            }
            val rows = page.getJSONArray("songlist")
            val before = result.size
            tracks(rows).forEach { result.putIfAbsent(it.id, it) }
            offset += rows.length()
            val total = page.optInt("total_song_num")
            val lastPage = if (total > 0) offset >= total else rows.length() < pageSize
            if (lastPage || result.size == before) break
        }
        return result.values.take(CHART_SIZE)
    }

    internal fun rankedTracks(payload: JSONObject): List<Track> {
        if (payload.optInt("retCode") != 0) throw IOException("QQ 音乐排行榜读取失败")
        val songs = tracks(payload.getJSONArray("songInfoList")).distinctBy(Track::providerSongID).associateBy(Track::providerSongID)
        return payload.getJSONObject("data").getJSONArray("song").objects().mapNotNull { rank ->
            rank.string("songId")?.let(songs::get)
        }.distinctBy(Track::id).take(CHART_SIZE)
    }

    fun playlists(account: Map<String, String>): List<CatalogEntry> {
        val uid = account["uin"] ?: return emptyList()
        val key = account["qqmusic_key"] ?: return emptyList()
        val gtk = QQLogin.hash5381(key).toString()
        val cookie = cookie(account)
        val profile = "https://y.qq.com/portal/profile.html"
        val created = runCatching {
            get("https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss", mapOf(
                "hostUin" to "0", "hostuin" to uid, "sin" to "0", "size" to "200", "g_tk" to gtk,
                "loginUin" to uid, "format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8",
                "notice" to "0", "platform" to "yqq.json", "needNewCode" to "0",
            ), cookie, profile)
        }
        val saved = runCatching {
            get("https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg", mapOf("ct" to "20",
                "cid" to "205360956", "userid" to uid, "reqtype" to "3", "sin" to "0", "ein" to "80", "g_tk" to gtk),
                cookie, profile)
        }
        if (created.isFailure && saved.isFailure) throw IOException("QQ 音乐歌单读取失败")
        fun entries(response: JSONObject?, field: String, owned: Boolean): List<CatalogEntry> {
            val rows = response?.optJSONObject("data")?.optJSONArray(field) ?: response?.optJSONArray(field) ?: return emptyList()
            return (0 until rows.length()).mapNotNull { index ->
                val item = rows.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("tid", item.optString("dissid", item.optString("disstid"))).toLongOrNull()
                    ?.takeIf { it > 0 } ?: return@mapNotNull null
                val title = item.optString("diss_name", item.optString("dissname", item.optString("title"))).takeIf(String::isNotBlank)
                    ?: return@mapNotNull null
                val art = item.optString("diss_cover", item.optString("logo")).takeIf { it.startsWith("https://") }
                val liked = owned && item.optInt("dirid", item.optInt("dirId")) == 201
                val count = item.string("songNum", "song_cnt", "songnum", "total_song_num")?.toIntOrNull() ?: 0
                CatalogEntry(id, title, "", art, CatalogKind.Playlists, MusicProvider.QQ,
                    owned = owned, likedList = liked, trackCount = count)
            }
        }
        return (entries(created.getOrNull(), "disslist", true) + entries(saved.getOrNull(), "cdlist", false))
            .distinctBy(CatalogEntry::id)
    }

    fun collection(entry: CatalogEntry): List<Track> {
        if (entry.isChart) return chartSongs(entry.id)
        if (entry.kind == CatalogKind.Artists || entry.kind == CatalogKind.Albums) return catalogTracks(entry)
        val session = credentials
        val response = get("https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg", mapOf(
            "type" to "1", "json" to "1", "utf8" to "1", "onlysong" to "0", "new_format" to "1",
            "disstid" to entry.id.toString(), "loginUin" to (session["uin"] ?: "0"), "hostUin" to "0",
            "format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8", "notice" to "0",
            "platform" to "yqq.json", "needNewCode" to "0",
        ), cookie(session), "https://y.qq.com/n/yqq/playlist")
        return tracks(response.optJSONArray("cdlist")?.optJSONObject(0)?.optJSONArray("songlist"))
    }

    private fun catalogTracks(entry: CatalogEntry): List<Track> {
        val mid = entry.remoteKey?.takeIf(midFormat::matches) ?: throw IOException("QQ 音乐详情缺少编号")
        val artist = entry.kind == CatalogKind.Artists
        val module = if (artist) "musichall.song_list_server" else "music.musichallAlbum.AlbumSongList"
        val method = if (artist) "GetSingerSongList" else "GetAlbumSongList"
        val size = if (artist) 50 else 100
        val tracksByID = linkedMapOf<String, Track>()
        var offset = 0
        repeat(if (artist) 2 else 10) {
            val body = publicOperation(module, method, JSONObject()
                .put(if (artist) "singerMid" else "albumMid", mid).put("begin", offset)
                .put("num", size).put("order", if (artist) 1 else 2))
            val songs = body.optJSONArray("songList") ?: body.optJSONArray("songlist")
                ?: throw IOException("QQ 音乐详情响应不完整")
            val previous = tracksByID.size
            tracks(songs).forEach { tracksByID.putIfAbsent(it.id, it) }
            if (songs.length() < size || previous == tracksByID.size) return tracksByID.values.toList()
            offset += songs.length()
        }
        return tracksByID.values.toList()
    }

    fun artistAlbumPage(entry: CatalogEntry, offset: Int): CatalogPage {
        val mid = entry.remoteKey?.takeIf(midFormat::matches) ?: throw IOException("QQ 音乐歌手缺少编号")
        val result = publicOperation("music.musichallAlbum.AlbumListServer", "GetAlbumList", JSONObject()
            .put("singerMid", mid).put("order", 1).put("begin", offset).put("num", ARTIST_ALBUM_PAGE_SIZE))
        val rows = result.optJSONArray("albumList") ?: throw IOException("QQ 音乐专辑列表响应不完整")
        val albums = distinctCatalog(rows.objects().mapNotNull { raw ->
            catalogEntry(raw.optJSONObject("albumInfo") ?: raw, CatalogKind.Albums)?.copy(subtitle = entry.title)
        })
        val next = (offset + rows.length()).toString().takeIf { rows.length() == ARTIST_ALBUM_PAGE_SIZE }
        return CatalogPage(albums, next)
    }

    private fun tracks(songs: JSONArray?): List<Track> =
        (0 until (songs?.length() ?: 0)).mapNotNull { index ->
            val row = songs?.optJSONObject(index) ?: return@mapNotNull null
            val song = row.optJSONObject("songInfo") ?: row.optJSONObject("track_info") ?: row.optJSONObject("data") ?: row
            val mid = song.string("songmid", "mid")?.takeIf(midFormat::matches) ?: return@mapNotNull null
            val singers = song.optJSONArray("singer")
            val artist = (0 until (singers?.length() ?: 0)).mapNotNull {
                singers?.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank)
            }.joinToString(" / ")
            val album = song.optJSONObject("album")
            val albumMid = song.optString("albummid", song.optString("albumMID", album?.optString("mid").orEmpty()))
                .takeIf(midFormat::matches)
            val mediaMid = song.optJSONObject("file")?.optString("media_mid")?.takeIf(midFormat::matches)
                ?: song.optString("strMediaMid").takeIf(midFormat::matches)
                ?: song.optString("media_mid").takeIf(midFormat::matches)
            Track("qq:$mid", song.optString("songname", song.optString("name")), artist,
                song.optString("albumname", album?.optString("name").orEmpty()),
                albumMid?.let { "https://y.gtimg.cn/music/photo_new/T002R300x300M000$it.jpg" },
                song.optLong("interval") * 1000L, mediaMid = mediaMid,
                providerSongID = song.string("songid", "id"))
        }.distinctBy(Track::id)

    fun stream(mid: String, mediaMid: String?): URI = stream(mid, mediaMid, AudioQuality.Standard)

    fun stream(mid: String, mediaMid: String?, quality: AudioQuality): URI {
        if (!midFormat.matches(mid)) throw TrackUnavailable()
        val preferred = mediaMid?.takeIf(midFormat::matches) ?: mid
        val tiers = when {
            quality >= AudioQuality.Lossless -> listOf("F000" to "flac", "M800" to "mp3", "M500" to "mp3")
            quality >= AudioQuality.Extra -> listOf("M800" to "mp3", "M500" to "mp3")
            else -> listOf("M500" to "mp3")
        }
        val names = tiers.flatMap { (prefix, ext) ->
            listOf("$prefix$mid$preferred.$ext", "$prefix$preferred.$ext", "$prefix$mid$mid.$ext", "$prefix$mid.$ext")
        }.distinct()
        val account = credentials
        val uin = account["uin"] ?: "0"
        val key = account["qqmusic_key"].orEmpty()
        val comm = JSONObject().put("uin", uin.toLongOrNull() ?: 0).put("format", "json")
            .put("ct", if (key.isEmpty()) 24 else 19).put("cv", 0).put("g_tk", QQLogin.hash5381(key))
        if (key.isNotEmpty()) comm.put("authst", key)
        val params = JSONObject().put("filename", JSONArray(names)).put("guid", guid)
            .put("songmid", JSONArray(List(names.size) { mid })).put("songtype", JSONArray(List(names.size) { 0 }))
            .put("uin", uin).put("loginflag", if (key.isEmpty()) 0 else 1).put("platform", "20")
        val request = JSONObject().put("comm", comm)
            .put("req", JSONObject().put("module", "CDN.SrfCdnDispatchServer").put("method", "GetCdnDispatch")
                .put("param", JSONObject().put("guid", guid).put("calltype", 0).put("userip", "")))
            .put("req_0", JSONObject().put("module", "vkey.GetVkeyServer").put("method", "CgiGetVkey").put("param", params))
        val answer = get("https://u.y.qq.com/cgi-bin/musicu.fcg", mapOf("format" to "json", "data" to request.toString()), cookie(account))
            .optJSONObject("req_0")?.optJSONObject("data") ?: throw TrackUnavailable()
        val resources = answer.optJSONArray("midurlinfo") ?: throw TrackUnavailable()
        val hosts = answer.optJSONArray("sip")
        val bases = ((0 until (hosts?.length() ?: 0)).mapNotNull { hosts?.optString(it) } + cdnFallbacks)
            .mapNotNull { host ->
                val address = host.trim().trimEnd('/') + "/"
                parseHttps(address.replaceFirst("http://", "https://"))
            }.distinct()
        val candidates = linkedSetOf<URI>()
        for (index in 0 until resources.length()) {
            val path = resources.optJSONObject(index)?.optString("purl").orEmpty()
            if (path.isEmpty()) continue
            val direct = parseHttps(path)
            if (direct != null) {
                candidates.add(direct)
                continue
            }
            if (path.startsWith("//") || path.contains("://")) continue
            for (base in bases) {
                val uri = runCatching { base.resolve(path) }.getOrNull() ?: continue
                if (uri.scheme == "https" && uri.host == base.host) candidates.add(uri)
            }
        }
        for (candidate in candidates.take(6)) {
            if (hasAudio(candidate)) return candidate
        }
        throw TrackUnavailable()
    }

    fun comments(id: String, hot: Boolean, cursor: String?): CommentsPage {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val connection = URI("https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg?format=json&cid=205360772&reqtype=2")
            .toURL().openConnection() as HttpURLConnection
        val body = "biztype=1&topid=${URLEncoder.encode(id, "UTF-8")}&LoginUin=0&cmd=8&pagenum=$page&pagesize=20"
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            connection.setRequestProperty("Referer", PLAYER)
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.outputStream.use { it.write(body.toByteArray()) }
            if (connection.responseCode !in 200..299) throw IOException("QQ 评论暂时不可用")
            val json = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val group = json.optJSONObject(if (hot) "hot_comment" else "comment")
            val items = group?.optJSONArray("commentlist").objects()
            val rows = items.mapNotNull { item ->
                commentRow(item.string("commentid", "rootcommentid"), item.string("nick", "rootcommentnick")?.removePrefix("@"),
                    item.string("rootcommentcontent"), item.optInt("praisenum"))
            }
            return CommentsPage(rows, (page + 1).toString().takeIf { !hot && items.size >= 20 })
        } finally {
            connection.disconnect()
        }
    }

    fun lyrics(mid: String): TrackLyrics {
        val response = get("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg",
            mapOf("songmid" to mid, "format" to "json", "nobase64" to "1", "g_tk" to "5381"))
        return TrackLyrics(decodeLyric(response.optString("lyric")), decodeLyric(response.optString("trans")), "", "")
    }

    private val cdnFallbacks = listOf(
        "https://isure.stream.qqmusic.qq.com/", "https://dl.stream.qqmusic.qq.com/",
        "https://ws.stream.qqmusic.qq.com/", "https://streamoc.music.tc.qq.com/",
    )

    private fun hasAudio(uri: URI): Boolean = runCatching {
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 2_500
            connection.readTimeout = 2_500
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Range", "bytes=0-127")
            connection.setRequestProperty("Referer", "https://y.qq.com/")
            if (connection.responseCode !in 200..299) return@runCatching false
            val type = connection.contentType?.substringBefore(';').orEmpty()
            if (type.startsWith("audio/")) return@runCatching true
            if (type != "application/octet-stream") return@runCatching false
            val header = ByteArray(4)
            java.io.DataInputStream(connection.inputStream).use { it.readFully(header) }
            header.contentEquals("fLaC".toByteArray()) || header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte() ||
                (header[0].toInt() and 255) == 255 && (header[1].toInt() and 224) == 224
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)

    private fun decodeLyric(value: String): String =
        runCatching { String(Base64.getDecoder().decode(value), Charsets.UTF_8) }.getOrDefault(value)

    private fun parseHttps(raw: String): URI? =
        runCatching { URI(raw) }.getOrNull()?.takeIf { it.scheme.equals("https", true) && it.host != null }

    private fun cookie(account: Map<String, String>): String {
        val user = account["uin"] ?: return "uin=0; qqmusic_fromtag=66"
        val key = account["qqmusic_key"] ?: return "uin=0; qqmusic_fromtag=66"
        return "uin=$user; qqmusic_key=$key; qm_keyst=$key; musickey=$key; qqmusic_fromtag=66"
    }

    private fun get(
        endpoint: String, parameters: Map<String, String>, cookie: String = "uin=0; qqmusic_fromtag=66",
        referer: String = PLAYER,
    ): JSONObject {
        val query = parameters.entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val connection = URI("$endpoint?$query").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 QQMusic/9.0.5")
            connection.setRequestProperty("Referer", referer)
            connection.setRequestProperty("Cookie", cookie)
            if (connection.responseCode != 200) throw IOException("QQ 音乐请求失败（HTTP ${connection.responseCode}）")
            val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            val response = JSONObject(raw.substringAfter('{').substringBeforeLast('}').let { "{$it}" })
            if (response.optInt("code") != 0) throw IOException("QQ 音乐当前不可用（${response.optInt("code")}）")
            return response
        } finally {
            connection.disconnect()
        }
    }
}

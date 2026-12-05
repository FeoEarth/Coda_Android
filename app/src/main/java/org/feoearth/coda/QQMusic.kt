// SPDX-License-Identifier: AGPL-3.0-or-later
// Search, lyric and anonymous vkey wire formats adapted from Coda's QQMusicAPI.swift.
package org.feoearth.coda

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

internal object QQMusic {
    private const val PLAYER = "https://y.qq.com/portal/player.html"
    private const val CHART_SIZE = 100
    private val midFormat = Regex("[A-Za-z0-9]{1,32}")

    @Volatile var credentials: Map<String, String> = emptyMap()
    @Volatile private var vault: AccountVault? = null
    private val renewalLock = Any()
    private val nextRenewal = mutableMapOf<String, Long>()

    fun configure(context: Context) {
        QQCollectionTransport.configure(context)
        vault = AccountVault(context.applicationContext)
    }

    /** A rotated key is applied only to the account that made the request. */
    fun renewSession(force: Boolean = false): Boolean = synchronized(renewalLock) {
        val original = credentials
        val account = QQCredential.parse(original) ?: return@synchronized false
        val refreshToken = original["refresh_token"].orEmpty()
        val refreshKey = original["refresh_key"].orEmpty()
        if (refreshToken.isEmpty() && refreshKey.isEmpty()) return@synchronized false
        val now = System.currentTimeMillis() / 1000L
        val expiry = original["musickeyCreateTime"]?.toLongOrNull()?.let { created ->
            original["keyExpiresIn"]?.toLongOrNull()?.takeIf { it > 0 }?.let { created + it }
        }
        if ((nextRenewal[account.id] ?: 0) > now || !force && (expiry == null || expiry - 21_600 > now)) {
            return@synchronized false
        }
        val fields = JSONObject().put("openid", original["openid"].orEmpty()).put("refresh_token", refreshToken)
            .put("str_musicid", account.id).put("musickey", account.key).put("unionid", original["unionid"].orEmpty())
            .put("refresh_key", refreshKey).put("loginMode", 2)
        val replacement = runCatching {
            qqLoginCredentials(QQCollectionTransport.login("Login", fields, credential = account),
                account.loginType, original["nickname"])
        }.getOrNull()
        nextRenewal[account.id] = now + if (replacement == null) 300 else 600
        if (replacement == null || replacement["uin"] != account.id || credentials != original) return@synchronized false
        val merged = original + replacement + if (replacement["musickeyCreateTime"] == null && "keyExpiresIn" in original) {
            mapOf("musickeyCreateTime" to now.toString())
        } else emptyMap()
        if (vault?.updateQQSession(original, merged) == false || credentials != original) return@synchronized false
        credentials = merged
        true
    }

    fun accountOperation(module: String, method: String, params: JSONObject, session: Map<String, String> = credentials): JSONObject {
        val account = QQCredential.parse(session) ?: throw IOException("请先登录 QQ 音乐")
        val current = QQCredential.parse(credentials)?.takeIf { it.id == account.id } ?: throw IOException("QQ 音乐账号已切换")
        return try {
            QQCollectionTransport.call(module, method, params, current)
        } catch (error: QQServiceError) {
            if (!QQServiceError.isExpired(error.code)) throw error
            val latest = QQCredential.parse(credentials)?.takeIf { it.id == account.id } ?: throw error
            if (latest.key == current.key && !renewSession(force = true)) throw error
            val replacement = QQCredential.parse(credentials)?.takeIf { it.id == account.id && it.key != current.key } ?: throw error
            QQCollectionTransport.call(module, method, params, replacement)
        }
    }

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

    internal fun publicOperation(module: String, method: String, params: JSONObject): JSONObject {
        val comm = JSONObject().put("ct", 24).put("cv", 0).put("uin", 0).put("g_tk", 5381).put("platform", "yqq")
        return musicu("req_1", module, method, params, comm)
    }

    internal fun musicu(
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

    fun searchCatalog(keyword: String, kind: CatalogKind, page: Int = 1, anonymous: Boolean = false): CatalogResults {
        val (type, field) = when (kind) {
            CatalogKind.Songs -> 7 to "item_song"
            CatalogKind.Artists -> 1 to "singer"
            CatalogKind.Albums -> 2 to "item_album"
            CatalogKind.Playlists -> 3 to "item_songlist"
        }
        val comm = JSONObject().put("ct", 11).put("cv", "1003006").put("v", "1003006")
            .put("tmeAppID", "qqmusiclight").put("nettype", "NETWORK_WIFI").put("udid", "0").put("uid", "0")
        val params = JSONObject().put("search_id", searchID()).put("remoteplace", "search.android.keyboard")
            .put("query", keyword).put("search_type", type).put("num_per_page", 20).put("page_num", page.coerceAtLeast(1))
            .put("highlight", 0).put("nqc_flag", 0).put("page_id", 1).put("grp", 1)
        val data = if (!anonymous && QQCredential.parse(credentials) != null) {
            if (kind == CatalogKind.Songs) params.put("search_type", 0)
            accountOperation("music.search.SearchCgiService", "DoSearchForQQMusicLite", params)
        } else musicu("req_0", "music.search.SearchCgiService", "DoSearchForQQMusicLite", params, comm,
            agent = "okhttp/3.14.9", cookieHeader = "tmeLoginType=-1")
        val body = data.optJSONObject("body") ?: throw IOException("QQ 音乐分类搜索响应不完整")
        val rows = body.optJSONArray(field) ?: if (kind == CatalogKind.Songs) body.optJSONArray("song") else null
        val meta = data.optJSONObject("meta")
        val next = meta?.optInt("nextpage")?.takeIf { it > page && (rows?.length() ?: 0) > 0 }
        return if (kind == CatalogKind.Songs) CatalogResults(tracks = tracks(rows), nextOffset = next)
        else CatalogResults(entries = distinctCatalog(rows.objects().mapNotNull { catalogEntry(it, kind) }), nextOffset = next)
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

    internal fun chartDetails(id: Long, limit: Int = CHART_SIZE): CollectionDetails {
        val params = JSONObject().put("topid", id).put("offset", 0).put("num", limit)
        val request = JSONObject().put("comm", JSONObject().put("ct", 24).put("cv", 0).put("format", "json"))
            .put("req_0", JSONObject().put("module", "musicToplist.ToplistInfoServer").put("method", "GetDetail").put("param", params))
        val details = try {
            val reply = get("https://u.y.qq.com/cgi-bin/musicu.fcg", mapOf("format" to "json", "data" to request.toString()))
            val block = reply.getJSONObject("req_0")
            if (block.optInt("code") != 0) throw IOException("QQ 音乐排行榜读取失败")
            rankedDetails(block.getJSONObject("data"), limit)
        } catch (_: Exception) {
            null
        }
        if (details != null && details.tracks.isNotEmpty()) return details

        val tracks = legacyRankedTracks(limit) { offset, pageSize ->
            get("https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg", mapOf(
                "format" to "json", "page" to "detail", "type" to "top", "topid" to id.toString(),
                "song_begin" to offset.toString(), "song_num" to pageSize.toString(),
            ))
        }
        return CollectionDetails(tracks, ranks = tracks.mapIndexed { index, track -> track.id to ChartRank(index + 1) }.toMap())
    }

    internal fun legacyRankedTracks(limit: Int = CHART_SIZE, loadPage: (offset: Int, pageSize: Int) -> JSONObject): List<Track> {
        val result = linkedMapOf<String, Track>()
        var offset = 0
        while (offset < limit) {
            val pageSize = minOf(50, limit - offset)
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
        return result.values.take(limit)
    }

    internal fun rankedTracks(payload: JSONObject): List<Track> = rankedDetails(payload).tracks

    internal fun rankedDetails(payload: JSONObject, limit: Int = CHART_SIZE): CollectionDetails {
        if (payload.optInt("retCode") != 0) throw IOException("QQ 音乐排行榜读取失败")
        val songs = tracks(payload.getJSONArray("songInfoList")).distinctBy(Track::providerSongID).associateBy(Track::providerSongID)
        val chart = payload.getJSONObject("data")
        val entries = chart.getJSONArray("song").objects().mapIndexedNotNull { index, row ->
            val track = row.string("songId")?.let(songs::get) ?: return@mapIndexedNotNull null
            val rank = row.optInt("rank", index + 1).coerceAtLeast(1)
            val value = row.string("rankValue").orEmpty()
            val type = row.optInt("rankType")
            val previous = when (type) {
                1, 2 -> value.toIntOrNull()?.takeIf { it >= 0 }?.let { delta ->
                    (if (type == 1) rank + delta else rank - delta).takeIf { it > 0 }
                }
                3 -> rank
                4 -> 0
                else -> null
            }
            val growth = if (type == 6) value.removeSuffix("%").toDoubleOrNull()?.takeIf(Double::isFinite) else null
            track to ChartRank(rank, previous, growth)
        }.distinctBy { it.first.id }.take(limit)
        return CollectionDetails(entries.map { it.first }, title = chart.string("title"),
            artwork = QQLibrary.qqImage(chart.string("frontPicUrl", "headPicUrl", "picUrl")),
            ranks = entries.associate { it.first.id to it.second })
    }

    fun playlists(account: Map<String, String>): List<CatalogEntry> = QQLibrary(account).playlists()

    internal fun legacyPlaylists(account: Map<String, String>): List<CatalogEntry> {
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
        if (entry.isChart) return chartDetails(entry.id).tracks
        if (entry.kind == CatalogKind.Artists || entry.kind == CatalogKind.Albums) return catalogTracks(entry)
        return QQLibrary(credentials).playlist(entry).tracks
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

    internal fun tracks(songs: JSONArray?): List<Track> =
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
            Track("qq:$mid", song.string("songname", "name", "title").orEmpty(), artist,
                song.optString("albumname", album?.optString("name").orEmpty()),
                albumMid?.let { "https://y.gtimg.cn/music/photo_new/T002R300x300M000$it.jpg" },
                song.optLong("interval") * 1000L, mediaMid = mediaMid,
                providerSongID = song.string("songid", "id"), albumMid = albumMid,
                artists = singers.objects().mapNotNull { row ->
                    row.string("name")?.let { TrackArtist(it, row.optLong("id"), row.string("mid", "singer_mid"), row.lyricAliases()) }
                }, aliases = song.lyricAliases(), isrc = song.string("isrc", "ISRC"))
        }.distinctBy(Track::id)

    fun stream(mid: String, mediaMid: String?): URI = stream(mid, mediaMid, AudioQuality.Standard)

    fun stream(mid: String, mediaMid: String?, quality: AudioQuality): URI =
        QQPlayback.resolve(mid, mediaMid, quality).url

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
            val status = json.string("code", "retcode")?.toIntOrNull()
            if (status != null && status != 0) throw IOException("QQ 评论暂时不可用（$status）")
            val regular = json.optJSONObject("comment")
            val group = if (hot) json.optJSONObject("hot_comment") else regular
            val items = group?.optJSONArray("commentlist").objects()
            val total = regular?.commentCount("commenttotal")?.takeIf { it > 0 || items.isEmpty() }
            fun author(item: JSONObject) = commentAuthor(item.string("uin", "userId"),
                item.string("nick", "rootcommentnick", "nickname")?.removePrefix("@"), item.string("avatarurl", "avatarUrl"))
            val rows = items.mapNotNull { item ->
                val key = listOfNotNull(item.string("rootcommentid"), item.string("commentid"))
                    .joinToString("_").takeIf(String::isNotEmpty)
                val replies = item.commentReplies("beReplied", "reply_comments", "replies") {
                    author(it.optJSONObject("user") ?: it)
                }.map { it.copy(content = it.content?.let(::decodeCommentText)) }
                commentRow(key, author(item), item.string("rootcommentcontent", "commentcontent")?.let(::decodeCommentText),
                    item.commentCount("praisenum") ?: 0, item.commentFlag("isPraise", "ispraise") == true,
                    commentTime(item.string("time")), replies, fallbackName = "QQ 音乐用户")
            }
            val more = total?.let { (page + 1L) * 20 < it } ?: (items.size >= 20)
            return CommentsPage(rows, (page + 1).toString().takeIf { !hot && items.isNotEmpty() && more }, total)
        } finally {
            connection.disconnect()
        }
    }

    private val commentEmojiPattern = Regex("""\[em\](e\d+)\[/em\]""")
    private val commentEmojis = mapOf(
        "e400846" to "😘",
        "e400874" to "😴",
        "e400825" to "😃",
        "e400847" to "😙",
        "e400835" to "😍",
        "e400873" to "😳",
        "e400836" to "😎",
        "e400867" to "😭",
        "e400832" to "😊",
        "e400837" to "😏",
        "e400875" to "😫",
        "e400831" to "😉",
        "e400855" to "😡",
        "e400823" to "😄",
        "e400862" to "😨",
        "e400844" to "😖",
        "e400841" to "😓",
        "e400830" to "😈",
        "e400828" to "😆",
        "e400833" to "😋",
        "e400822" to "😀",
        "e400843" to "😕",
        "e400829" to "😇",
        "e400824" to "😂",
        "e400834" to "😌",
        "e400877" to "😷",
        "e400132" to "🍉",
        "e400181" to "🍺",
        "e401067" to "☕️",
        "e400186" to "🥧",
        "e400343" to "🐷",
        "e400116" to "🌹",
        "e400126" to "🍃",
        "e400613" to "💋",
        "e401236" to "❤️",
        "e400622" to "💔",
        "e400637" to "💣",
        "e400643" to "💩",
        "e400773" to "🔪",
        "e400102" to "🌛",
        "e401328" to "🌞",
        "e400420" to "👏",
        "e400914" to "🙌",
        "e400408" to "👍",
        "e400414" to "👎",
        "e401121" to "✋",
        "e400396" to "👋",
        "e400384" to "👉",
        "e401115" to "✊",
        "e400402" to "👌",
        "e400905" to "🙈",
        "e400906" to "🙉",
        "e400907" to "🙊",
        "e400562" to "👻",
        "e400932" to "🙏",
        "e400644" to "💪",
        "e400611" to "💉",
        "e400185" to "🎁",
        "e400655" to "💰",
        "e400325" to "🐥",
        "e400612" to "💊",
        "e400198" to "🎉",
        "e401685" to "⚡️",
        "e400631" to "💝",
        "e400768" to "🔥",
        "e400432" to "👑",
    )

    private fun decodeCommentText(text: String): String =
        commentEmojiPattern.replace(text) { commentEmojis[it.groupValues[1]].orEmpty() }.replace("\\n", "\n")

    fun lyrics(mid: String, songID: Long? = null): TrackLyrics {
        val resolved = songID?.takeIf { it > 0 } ?: QQPlayback.lookupSongId(mid)
        if (resolved != null && resolved > 0) {
            val wordPayload = runCatching { playLyricInfo(mid, resolved, wordTiming = true) }.getOrNull()
            val wordLyrics = wordPayload?.let { runCatching { QQMusicQrc.parse(it, encoded = true) }.getOrNull() }
            if (wordLyrics?.instrumental == true) return wordLyrics
            val lineLyrics = runCatching { QQMusicQrc.parse(playLyricInfo(mid, resolved, wordTiming = false), encoded = true) }.getOrNull()
            if (wordLyrics != null) return wordLyrics.copy(
                original = lineLyrics?.original?.takeIf(String::isNotBlank) ?: wordLyrics.original,
                translation = wordLyrics.translation.ifBlank { lineLyrics?.translation.orEmpty() },
                romanization = wordLyrics.romanization.ifBlank { lineLyrics?.romanization.orEmpty() },
            )
            if (lineLyrics != null) return lineLyrics
        }
        val response = get("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg",
            mapOf("songmid" to mid, "format" to "json", "nobase64" to "1", "g_tk" to "5381", "platform" to "yqq"))
        return QQMusicQrc.parse(response, encoded = true)
    }

    private fun playLyricInfo(mid: String, id: Long, wordTiming: Boolean): JSONObject {
        val comm = JSONObject().put("ct", 11).put("cv", "1003006").put("uin", 0).put("tmeAppID", "qqmusiclight")
        val params = JSONObject().put("songID", id).put("songMID", mid).put("crypt", 1).put("ct", 19).put("cv", 2111)
            .put("trans", 1).put("roma", 1).put("qrc", if (wordTiming) 1 else 0)
            .put("qrc_t", 0).put("lrc_t", 0).put("trans_t", 0).put("type", 0)
        val request = JSONObject().put("comm", comm).put("req_0", JSONObject()
            .put("module", "music.musichallSong.PlayLyricInfo").put("method", "GetPlayLyricInfo").put("param", params))
        val block = get("https://u.y.qq.com/cgi-bin/musicu.fcg", mapOf("data" to request.toString()),
            referer = "https://y.qq.com/").optJSONObject("req_0")
        if (block == null || block.optInt("code", -1) != 0) throw IOException("QQ 音乐歌词请求失败")
        return block.optJSONObject("data") ?: throw IOException("QQ 音乐歌词响应不完整")
    }

    private fun parseHttps(raw: String): URI? =
        runCatching { URI(raw) }.getOrNull()?.takeIf { it.scheme.equals("https", true) && it.host != null }

    internal fun cookie(account: Map<String, String>): String {
        val auth = QQCredential.parse(account) ?: return "uin=0; qqmusic_fromtag=66"
        val webCookies = listOf("wxuin", "p_uin", "wxopenid", "music_key", "wxskey", "wx_skey", "p_skey", "skey", "pt4_token")
            .mapNotNull { name -> account[name]?.takeIf(::qqCookieValue)?.let { "$name=$it" } }
        return (listOf("uin=${auth.id}", "qqmusic_key=${auth.key}", "qm_keyst=${auth.key}", "musickey=${auth.key}",
            "qqmusic_fromtag=66") + webCookies).joinToString("; ")
    }

    internal fun get(
        endpoint: String, parameters: Map<String, String>, cookie: String = "uin=0; qqmusic_fromtag=66",
        referer: String = PLAYER,
        desktop: Boolean = false,
    ): JSONObject {
        val query = parameters.entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val connection = URI("$endpoint?$query").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            if (desktop) connection.setRequestProperty("Origin", "https://y.qq.com")
            connection.setRequestProperty("User-Agent",
                if (desktop) "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:80.0) Gecko/20100101 Firefox/80.0"
                else "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 QQMusic/9.0.5")
            connection.setRequestProperty("Referer", referer)
            connection.setRequestProperty("Cookie", cookie)
            if (connection.responseCode != 200) throw IOException("QQ 音乐请求失败（HTTP ${connection.responseCode}）")
            val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            val response = JSONObject(raw.substringAfter('{').substringBeforeLast('}').let { "{$it}" })
            if (response.optInt("code") != 0) throw QQServiceError(response.optInt("code"), "读取")
            return response
        } finally {
            connection.disconnect()
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda's KugouMusicAPI.swift and the Beans-Music MIT reference.
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID

internal object Kugou {
    private const val androidSalt = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
    private const val webSalt = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
    private const val standardSalt = "OIlwieks28dk2k092lksi2UIkp"
    private const val mobileUA = "Android15-1070-11440-46-0-DiscoveryDRADProtocol-wifi"
    private const val webUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
    private val hashFormat = Regex("[A-Fa-f0-9]{32}")
    private const val chartSize = 100
    private val chartLink = Regex(
        """<a\s+title="([^"]+)"[^>]*\bhref="https?://www\.kugou\.com/yy/rank/home/1-(\d+)\.html\?from=rank"[^>]*>(?:\s*<span[^>]*?background-image:url\(([^)]+)\))?""",
    )
    private const val publicSearchPlaylist = 1
    private val collectionKeyFormat = Regex("collection_[A-Za-z0-9_]{1,120}")
    private val specialTracks = Regex("""\b(?:var|let|const)\s+data\s*=\s*(?=\[)""")
    private val chartFeatures = Regex("""\bglobal\.features\s*=\s*(?=\[)""")

    @Volatile var mid: String = UUID.randomUUID().toString().replace("-", "")
    @Volatile var credentials: Map<String, String> = emptyMap()

    fun searchKeywords(query: String): List<String> {
        val body = if (query.isBlank()) {
            request("/api/v3/search/hot_tab", mapOf("navid" to "1", "plat" to "2"),
                host = "https://msearch.kugou.com", useStandardProfile = true, account = emptyMap())
        } else {
            request("/v2/getSearchTip", mapOf("keyword" to query, "AlbumTipCount" to "0",
                "CorrectTipCount" to "10", "MVTipCount" to "0", "MusicTipCount" to "10", "radiotip" to "1"),
                router = "searchtip.kugou.com", useStandardProfile = true, account = emptyMap())
        }
        if (body.optInt("status", 1) != 1 || body.optInt("error_code") != 0) {
            throw IOException("酷狗音乐暂时无法返回搜索联想")
        }
        return SearchKeywords.kugou(body, query.isBlank())
    }

    fun search(keyword: String): List<Track> = searchCatalog(keyword, CatalogKind.Songs).tracks

    fun searchCatalog(keyword: String, kind: CatalogKind, page: Int = 1): CatalogResults {
        val limit = 30
        val query = mapOf("keyword" to keyword, "page" to page.toString(), "pagesize" to limit.toString(),
            "platform" to "AndroidFilter", "privilegefilter" to "0", "area_code" to "1", "dopicfull" to "1",
            "iscorrection" to "1", "nocollect" to "0", "albumhide" to "0")
        val data = when (kind) {
            CatalogKind.Songs, CatalogKind.Albums -> try {
                publicCatalogRequest("/v2/search/song", query, router = "complexsearch.kugou.com")
            } catch (error: IOException) {
                get("https://songsearch.kugou.com/song_search_v2", query, mapOf("User-Agent" to webUA))
                    .optJSONObject("data") ?: throw error
            }
            CatalogKind.Artists -> publicCatalogRequest("/v1/search/author", query, router = "complexsearch.kugou.com")
            CatalogKind.Playlists -> publicCatalogRequest("/v1/search/special", query, router = "complexsearch.kugou.com")
        }
        val rows = (data.optJSONArray("lists") ?: data.optJSONArray("list") ?: data.optJSONArray("info"))
            ?: throw IOException("酷狗分类搜索响应不完整")
        val total = data.optInt("total", -1)
        val next = (page + 1).takeIf { rows.length() > 0 && if (total >= 0) page * limit < total else rows.length() >= limit }
        return when (kind) {
            CatalogKind.Songs -> CatalogResults(tracks = rows.objects().mapNotNull(::track).distinctBy(Track::id), nextOffset = next)
            CatalogKind.Albums -> CatalogResults(entries = albumsFrom(rows.objects().mapNotNull(::track)), nextOffset = next)
            else -> CatalogResults(entries = rows.objects().mapNotNull { searchEntry(it, kind) }.distinctBy(CatalogEntry::id), nextOffset = next)
        }
    }

    internal fun searchEntry(item: JSONObject, kind: CatalogKind): CatalogEntry? = when (kind) {
        CatalogKind.Artists -> {
            val id = item.first("AuthorId", "author_id", "authorid", "singerid", "id")?.toLongOrNull()
            val name = item.first("AuthorName", "author_name", "authorname", "singername", "name")?.let(::cleanCatalogText)
            if (id == null || id <= 0 || name.isNullOrBlank()) null else CatalogEntry(
                id, name, "", catalogCover(item.first("Avatar", "avatar", "pic", "imgurl", "img_url", "author_pic")),
                kind, MusicProvider.Kugou,
            )
        }
        CatalogKind.Playlists -> {
            val id = item.first("specialid", "listid", "id")?.toLongOrNull()
            val name = item.first("specialname", "name", "listname", "list_name", "title")?.let(::cleanCatalogText)
            val key = item.first("global_collection_id", "collection_id", "gid")?.takeIf(collectionKeyFormat::matches)
            if (id == null || id <= 0 || name.isNullOrBlank()) null else CatalogEntry(
                id, name, item.first("nickname", "username").orEmpty(),
                catalogCover(item.first("img", "pic", "imgurl", "cover", "sizable_cover", "list_pic")),
                kind, MusicProvider.Kugou, providerSource = publicSearchPlaylist, remoteKey = key,
            )
        }
        else -> null
    }

    internal fun albumsFrom(tracks: List<Track>): List<CatalogEntry> = tracks.mapNotNull { song ->
        val id = song.providerToken?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val title = cleanCatalogText(song.album).takeIf(String::isNotBlank) ?: return@mapNotNull null
        CatalogEntry(id, title, song.artist, song.artwork, CatalogKind.Albums, MusicProvider.Kugou)
    }.distinctBy(CatalogEntry::id)

    fun artistAlbums(artist: CatalogEntry): List<CatalogEntry> = albumsFrom(search(artist.title).filter { song ->
        song.artist.split(" / ", "、", "／").any { it.trim().equals(artist.title, ignoreCase = true) }
    })

    private fun catalogCover(url: String?) = https(url?.replace("{size}", "400"))?.toASCIIString()

    private val catalogMarkup = Regex("<[^>]+>")

    private fun cleanCatalogText(text: String): String = text.replace(catalogMarkup, "").trim()

    private fun publicCatalogRequest(
        path: String, query: Map<String, String> = emptyMap(), body: JSONObject? = null,
        router: String? = null, kgTid: String? = null,
    ): JSONObject {
        val response = request(path, query, body, router = router, kgTid = kgTid,
            useStandardProfile = true, account = emptyMap())
        if (response.optInt("status") != 1 || response.optInt("error_code") != 0) throw IOException("酷狗目录请求失败")
        return response.optJSONObject("data") ?: throw IOException("酷狗目录响应不完整")
    }

    fun charts(): List<CatalogEntry> {
        val entries = try {
            chartEntries(request("/ocean/v6/rank/list", mapOf("plat" to "2", "withsong" to "1", "parentid" to "0"),
                useStandardProfile = true, account = emptyMap()))
        } catch (_: Exception) {
            emptyList()
        }
        if (entries.isNotEmpty()) return entries
        val html = getText("https://www.kugou.com/yy/html/rank.html", headers = mapOf("User-Agent" to webUA))
        return webChartEntries(html).ifEmpty { throw IOException("酷狗排行榜列表读取失败") }
    }

    internal fun chartEntries(response: JSONObject): List<CatalogEntry> {
        if (response.optInt("status") != 1) throw IOException("酷狗排行榜列表读取失败")
        val data = response.optJSONObject("data") ?: response
        return data.rows("info", "ranklist", "list", "rank").mapNotNull { item ->
            val id = item.first("rankid", "rank_id", "id")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val title = item.first("rankname", "rank_name", "name", "title") ?: return@mapNotNull null
            val art = item.first("imgurl", "img_url", "img_9", "album_img_9", "cover")?.replace("{size}", "400")
            CatalogEntry(id, title, item.first("update_frequency", "updateFrequency").orEmpty(), https(art)?.toASCIIString(),
                CatalogKind.Playlists, MusicProvider.Kugou, isChart = true)
        }.distinctBy(CatalogEntry::id)
    }

    internal fun webChartEntries(html: String): List<CatalogEntry> = chartLink.findAll(html).mapNotNull { link ->
        val id = link.groupValues[2].toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val title = link.groupValues[1].replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").trim()
        if (title.isEmpty()) return@mapNotNull null
        CatalogEntry(id, title, "", https(link.groupValues[3])?.toASCIIString(),
            CatalogKind.Playlists, MusicProvider.Kugou, isChart = true)
    }.distinctBy(CatalogEntry::id).toList()

    private fun chartSongs(id: Long): List<Track> = rankedTracks(loadPage = { page ->
        val body = JSONObject().put("rank_id", id).put("rank_cid", 0).put("page", page).put("pagesize", chartSize)
            .put("show_portrait_mv", 1).put("show_type_total", 1).put("filter_original_remarks", 1)
            .put("area_code", 1).put("type", 1)
        request("/openapi/kmr/v2/rank/audio", emptyMap(), body, useStandardProfile = true, account = emptyMap(), kgTid = "369")
    }, loadWeb = { page ->
        getText("https://www.kugou.com/yy/rank/home/$page-$id.html", mapOf("from" to "rank"), mapOf("User-Agent" to webUA))
    })

    private data class ChartPage(val tracks: List<Track>, val total: Int = 0)

    internal fun rankedTracks(loadPage: (Int) -> JSONObject, loadWeb: (Int) -> String): List<Track> {
        val songs = linkedMapOf<String, Track>()
        val complete = try {
            appendChartPages(songs) { page ->
                val reply = loadPage(page)
                if (reply.optInt("status") != 1) throw IOException("酷狗排行榜曲目读取失败")
                val data = reply.getJSONObject("data")
                ChartPage(data.rows("songlist", "songs", "list", "info").mapNotNull(::track), data.optInt("total"))
            }
        } catch (_: Exception) {
            false
        }
        if (!complete) {
            try {
                appendChartPages(songs) { page ->
                    val html = loadWeb(page)
                    val marker = chartFeatures.find(html) ?: throw IOException("酷狗网页排行榜格式异常")
                    val rows = JSONTokener(html.substring(marker.range.last + 1)).nextValue() as? JSONArray
                    ChartPage(rows.objects().mapNotNull(::track))
                }
            } catch (error: Exception) {
                if (songs.isEmpty()) throw error
            }
        }
        if (songs.isEmpty()) throw IOException("酷狗排行榜曲目读取失败")
        return songs.values.toList()
    }

    private fun appendChartPages(songs: MutableMap<String, Track>, load: (Int) -> ChartPage): Boolean {
        // Both sources can cap pages at about 20 tracks or repeat page one. The web chart may
        // also start with tracks already read from the API, so track page progress per source.
        val seen = mutableSetOf<String>()
        for (page in 1..6) {
            val result = load(page)
            val before = seen.size
            for (track in result.tracks) {
                seen.add(track.id)
                songs.putIfAbsent(track.id, track)
                if (songs.size == chartSize) return true
            }
            if (result.total in 1..seen.size) return true
            if (seen.size == before) break
        }
        return false
    }

    fun qrKey(): String {
        val params = mapOf("appid" to "1001", "type" to "1", "plat" to "4", "srcappid" to "2919",
            "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=3116&")
        val response = request("/v2/qrcode", params, host = "https://login-user.kugou.com",
            router = "login-user.kugou.com", useWebProfile = true, account = emptyMap())
        val data = response.optJSONObject("data") ?: response
        return data.first("qrcode", "key") ?: throw IOException("无法生成酷狗登录二维码")
    }

    fun qrUrl(key: String) =
        "https://h5.kugou.com/apps/loginQRCode/html/index.html?" + form(mapOf("qrcode" to key))

    fun poll(key: String): LoginPoll {
        val response = request("/v2/get_userinfo_qrcode", mapOf(
            "plat" to "4", "appid" to "3116", "srcappid" to "2919", "qrcode" to key,
        ), host = "https://login-user.kugou.com", router = "login-user.kugou.com",
            useWebProfile = true, account = emptyMap())
        val data = response.optJSONObject("data") ?: response
        val token = data.first("token", "user_token", "access_token")?.takeIf {
            it.length <= 4096 && it.all { char -> char.code in 33..126 && char !in ";," }
        }
        val id = data.first("userid", "user_id", "uid", "kugooid")?.takeIf {
            it.toLongOrNull()?.let { value -> value > 0 } == true
        }
        if (id != null && token != null) return LoginPoll(803, buildMap {
            put("userid", id)
            put("token", token)
            put("nickname", data.first("nickname", "nick", "username").orEmpty())
            val avatar = data.first("avatar", "pic", "headimg", "headurl")?.replace("{size}", "240")
            https(avatar)?.toASCIIString()?.let { put("avatar", it) }
        })
        val code = when (data.optInt("status", response.optInt("status"))) { 2 -> 802; 3 -> 800; else -> 801 }
        return LoginPoll(code, emptyMap())
    }

    fun accountValidity(account: Map<String, String>): AccountValidity {
        if (account["userid"].isNullOrBlank() || account["token"].isNullOrBlank()) return AccountValidity.Expired
        val response = request("/v1/user_verify", mapOf("module_id" to "51"), account = account,
            router = "trackercdngz.kugou.com")
        if (response.optInt("status") != 1) return AccountValidity.Unknown
        return when (response.optJSONObject("data")?.optInt("valid", -1)) {
            1 -> AccountValidity.Valid
            0 -> AccountValidity.Expired
            else -> AccountValidity.Unknown
        }
    }

    fun playlists(account: Map<String, String>): List<CatalogEntry> {
        val id = account["userid"]?.toLongOrNull() ?: return emptyList()
        val params = mapOf("total_ver" to "979", "type" to "2", "page" to "1", "pagesize" to "200")
        val body = JSONObject().put("total_ver", 979).put("type", 2).put("page", 1).put("pagesize", 200)
            .put("userid", id).put("token", account["token"])
        val response = request("/v7/get_all_list", params, body, router = "cloudlist.service.kugou.com", account = account)
        val code = response.optInt("error_code", response.optInt("code"))
        if (code !in listOf(0, 200) || response.optInt("status") == 0) throw IOException("酷狗账号歌单读取失败")
        val data = response.optJSONObject("data") ?: response
        return data.rows("lists", "list", "info", "playlist", "listinfo").mapNotNull { item ->
            val listID = item.first("listid", "list_id", "specialid", "id")?.toLongOrNull()?.takeIf { it > 0 }
                ?: return@mapNotNull null
            val title = item.first("name", "listname", "list_name", "specialname") ?: return@mapNotNull null
            val liked = title in setOf("我喜欢", "我的喜欢", "我喜欢的音乐", "喜欢的音乐")
            val count = item.first("count", "song_count", "total", "file_count", "songcount")?.toIntOrNull() ?: 0
            CatalogEntry(listID, title, "", https(item.first("pic", "img", "image")?.replace("{size}", "240"))?.toString(),
                CatalogKind.Playlists, MusicProvider.Kugou, remoteKey = item.first("create_gid", "createGid")
                    ?.takeIf(collectionKeyFormat::matches), likedList = liked, trackCount = count)
        }.distinctBy(CatalogEntry::id)
    }

    fun recentPlays(account: Map<String, String>): List<ListeningEntry> {
        val uid = account["userid"]?.toLongOrNull()?.takeIf { it > 0 } ?: throw IOException("请登录酷狗音乐")
        val token = account["token"]?.takeIf(String::isNotBlank) ?: throw IOException("请登录酷狗音乐")
        val plays = linkedMapOf<String, ListeningEntry>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        repeat(20) {
            val body = JSONObject().put("userid", uid).put("token", token)
                .put("source_classify", "app").put("to_subdivide_sr", 1).put("bp", cursor)
            val response = request("/playhistory/v1/get_songs", emptyMap(), body, account = account)
            val page = response.optJSONObject("data")
            val rows = page?.optJSONArray("songs")
            if (response.optInt("status") != 1 || response.optInt("error_code") != 0 || page == null || rows == null) {
                throw IOException("酷狗历史记录读取失败")
            }
            for (row in rows.objects()) {
                val info = row.optJSONObject("info") ?: continue
                val time = playedAtMillis(row.optDouble("ot")) ?: continue
                if (!info.has("mixsongid")) info.put("mixsongid", row.opt("mxid"))
                val track = track(info) ?: continue
                val duration = info.first("duration", "timelen")?.toLongOrNull()?.coerceAtLeast(0) ?: track.duration
                plays.putIfAbsent(track.id, ListeningEntry(track.copy(duration = duration), playedAtMillis = time))
            }
            val next = page.first("bp")
            if (plays.size >= 500 || page.optInt("has_more") != 1 || rows.length() == 0 ||
                next == null || !cursors.add(next)) return plays.values.sortedByDescending { it.playedAtMillis }.take(500)
            cursor = next
        }
        return plays.values.sortedByDescending { it.playedAtMillis }.take(500)
    }

    fun collection(entry: CatalogEntry): List<Track> {
        if (entry.isChart) return chartSongs(entry.id)
        if (entry.kind == CatalogKind.Artists) return artistTracks(entry.id)
        if (entry.kind == CatalogKind.Albums) return albumTracks(entry.id)
        if (entry.providerSource == publicSearchPlaylist) return searchedPlaylistTracks(entry)
        val tracks = mutableListOf<JSONObject>()
        val account = credentials
        val uid = account["userid"]?.toLongOrNull() ?: throw IOException("请登录酷狗音乐")
        val publicKey = entry.remoteKey
        for (page in 1..50) {
            val data = if (publicKey != null) publicPlaylistPage(publicKey, tracks.size) else {
                val body = JSONObject().put("listid", entry.id.toString()).put("page", page).put("pagesize", 200)
                    .put("area_code", 1).put("show_relate_goods", 0).put("allplatform", 1).put("show_cover", 1)
                    .put("type", 0).put("userid", uid).put("token", account["token"])
                val response = request("/v4/get_list_all_file", mapOf("listid" to entry.id.toString(), "page" to page.toString(),
                    "pagesize" to "200"), body, router = "cloudlist.service.kugou.com", account = account)
                val code = response.optInt("error_code", response.optInt("code"))
                if (code !in listOf(0, 200) || response.optInt("status") != 1) throw IOException("酷狗歌单曲目读取失败")
                response.optJSONObject("data") ?: response
            }
            val rows = data.rows("songs", "songlist", "list", "info", "files")
            tracks += rows
            val total = data.optInt("count")
            if (rows.isEmpty() || if (total > 0) tracks.size >= total else rows.size < 200) break
        }
        return tracks.sortedBy { it.optInt("fsort", it.optInt("position")) }
            .mapNotNull(::track).distinctBy(Track::id)
    }

    private fun artistTracks(id: Long): List<Track> {
        val tracks = linkedMapOf<String, Track>()
        try {
            for (page in 1..2) {
                val body = publicCatalogRequest("/openapi/kmr/v2/audio_group/author", mapOf(
                    "author_id" to id.toString(), "area_code" to "all", "sort" to "1",
                    "page" to page.toString(), "pagesize" to "50", "replace_api_version" to "1",
                    "mvdata_need" to "1", "show_audio_honor" to "1", "show_audio_tag" to "1", "replace_need" to "1",
                ), kgTid = "36")
                val rows = body.optJSONArray("songs") ?: throw IOException("酷狗歌手曲目响应不完整")
                val before = tracks.size
                rows.objects().mapNotNull(::track).forEach { tracks.putIfAbsent(it.id, it) }
                if (rows.length() < 50 || tracks.size == before || page * 50 >= body.optInt("total", Int.MAX_VALUE)) break
            }
        } catch (error: Exception) {
            if (tracks.isNotEmpty()) return tracks.values.toList()
            val mobile = get("https://mobilecdn.kugou.com/api/v3/singer/song", mapOf(
                "format" to "json", "singerid" to id.toString(), "page" to "1", "pagesize" to "100",
                "sorttype" to "2", "sort" to "1", "with_res_tag" to "1", "identity" to "3",
                "plat" to "0", "area_code" to "1", "version" to "9108",
            ), mapOf("User-Agent" to webUA)).optJSONObject("data") ?: throw error
            return mobile.rows("info", "songs", "list").mapNotNull(::track).ifEmpty { throw error }.distinctBy(Track::id)
        }
        return tracks.values.toList()
    }

    private fun albumTracks(id: Long): List<Track> {
        val tracks = linkedMapOf<String, Track>()
        var parsed = 0
        for (page in 1..100) {
            val body = publicCatalogRequest("/v1/album_audio/lite",
                body = JSONObject().put("album_id", id).put("is_buy", "").put("page", page).put("pagesize", 30),
                router = "openapi.kugou.com", kgTid = "255")
            val rows = body.optJSONArray("songs") ?: throw IOException("酷狗专辑曲目响应不完整")
            val before = tracks.size
            albumTracks(rows, id).forEach { tracks.putIfAbsent(it.id, it) }
            parsed += rows.length()
            if (rows.length() < 30 || parsed >= body.optInt("total", Int.MAX_VALUE)) return tracks.values.toList()
            if (tracks.size == before) throw IOException("酷狗专辑分页未返回新曲目")
        }
        throw IOException("酷狗专辑曲目超出分页范围")
    }

    internal fun albumTracks(rows: JSONArray, albumId: Long): List<Track> = rows.objects()
        .filter { it.optJSONObject("base")?.first("album_id")?.toLongOrNull() == albumId }
        .mapNotNull(::track)

    private fun searchedPlaylistTracks(entry: CatalogEntry): List<Track> {
        val key = entry.remoteKey?.takeIf(collectionKeyFormat::matches)
        if (key != null) {
            runCatching { publicPlaylistTracks(key) }.getOrNull()?.let { return it }
        }
        val html = getText("https://www.kugou.com/yy/special/single/${entry.id}.html", headers = mapOf("User-Agent" to webUA))
        val marker = specialTracks.find(html) ?: throw IOException("酷狗网页歌单曲目格式异常")
        val rows = JSONTokener(html.substring(marker.range.last + 1)).nextValue() as? JSONArray
        return rows.objects().mapNotNull(::track).distinctBy(Track::id)
    }

    private fun publicPlaylistPage(key: String, offset: Int): JSONObject =
        publicCatalogRequest("/pubsongs/v2/get_other_list_file_nofilt",
            mapOf("global_collection_id" to key, "begin_idx" to offset.toString(), "pagesize" to "200",
                "area_code" to "1", "plat" to "1", "type" to "1", "mode" to "1", "personal_switch" to "1",
                "extend_fields" to "abtags,hot_cmt,popularization"))

    private fun publicPlaylistTracks(key: String): List<Track> {
        val tracks = linkedMapOf<String, Track>()
        var offset = 0
        repeat(50) {
            val body = publicPlaylistPage(key, offset)
            val rows = body.optJSONArray("songs") ?: throw IOException("酷狗公开歌单曲目响应不完整")
            val before = tracks.size
            rows.objects().mapNotNull(::track).forEach { tracks.putIfAbsent(it.id, it) }
            offset += rows.length()
            val total = body.optInt("count", -1)
            if (if (total >= 0) offset >= total else rows.length() < 200) return tracks.values.toList()
            if (tracks.size == before) throw IOException("酷狗歌单分页未返回新曲目")
        }
        return tracks.values.toList()
    }

    fun stream(hash: String, albumAudio: String?, album: String?): URI =
        stream(hash, albumAudio, album, AudioQuality.Standard)

    fun stream(hash: String, albumAudio: String?, album: String?, quality: AudioQuality): URI =
        audioResource(hash, albumAudio, album, quality).url

    private val streamTiers = listOf(
        AudioQuality.HiRes to "high", AudioQuality.Lossless to "flac",
        AudioQuality.Extra to "320", AudioQuality.Standard to "128",
    )

    fun audioResource(
        hash: String, albumAudio: String?, album: String?, quality: AudioQuality, duration: Long = 0,
    ): OfficialAudio = audioResource(Track("kugou:$hash", "", "", duration = duration,
        mediaMid = albumAudio, providerToken = album), quality)

    fun audioResource(
        track: Track, quality: AudioQuality, highest: Boolean = false, rejected: RejectedAudio = RejectedAudio(),
    ): OfficialAudio {
        val order = AudioQualityPolicy.order(MusicProvider.Kugou, quality, highest)
        val candidates = AudioCandidates(order, rejected)
        val reader = PlaybackReader(track, enrich = order.first() != AudioQuality.Standard)
        for ((tier, code) in streamTiers) {
            if (tier !in order) continue
            val resource = candidates.tryResource { reader.mobile(tier, code, rejected) }
            candidates.offer(resource, fallback = tier == AudioQuality.Standard)
            if (candidates.canStop(tier)) break
        }
        if (!candidates.canStop(order.first())) {
            candidates.offer(candidates.tryResource { reader.web(rejected) }, fallback = order.last() == AudioQuality.Standard)
        }
        reader.checkAccount()
        return candidates.result()
    }

    fun qualityOptions(track: Track): List<DetectedQuality> {
        val reader = PlaybackReader(track, enrich = true)
        val candidates = AudioCandidates(AudioQualityPolicy.basic, RejectedAudio())
        val media = streamTiers.mapNotNull { (tier, code) ->
            candidates.tryResource { reader.mobile(tier, code, RejectedAudio()) }
        }
        reader.checkAccount()
        return media.qualityOptions()
    }

    private class PlaybackReader(private val track: Track, enrich: Boolean) {
        private val account = credentials
        private val concept = account["token"] != null
        private val hash = track.id.removePrefix("kugou:").takeIf(hashFormat::matches) ?: throw TrackUnavailable()
        private val metadata = if (enrich && track.qualityHashes.size < streamTiers.size && track.canMatchPlaybackSource()) {
            runCatching {
                val matches = search("${track.title} ${track.artist.substringBefore(" / ")}").take(12)
                matches.firstOrNull { it.mediaMid != null && it.mediaMid == track.mediaMid }
                    ?: TrackMatch.find(track, matches)
            }.getOrNull()
        } else null

        fun checkAccount() {
            checkAudioRequest()
            if (credentials != account) throw IOException("酷狗音乐账号已切换")
        }

        fun mobile(tier: AudioQuality, code: String, rejected: RejectedAudio): OfficialAudio? {
            checkAccount()
            val files = listOfNotNull(track.qualityHashes[tier.wire], metadata?.qualityHashes?.get(tier.wire), hash).distinct()
            for (file in files) {
                val variant = "kugou/$code/$file"
                if (variant in rejected.variants) continue
                val params = playbackParams(file, metadata?.mediaMid ?: track.mediaMid, metadata?.providerToken ?: track.providerToken,
                    account, if (concept) "3116" else "1005")
                val reply = request("/v5/url", params + ("quality" to code), router = "trackercdngz.kugou.com",
                    account = account, useStandardProfile = !concept)
                val audio = checked(reply, variant) ?: continue
                if (rejected.accepts(audio)) return audio
            }
            return null
        }

        fun web(rejected: RejectedAudio): OfficialAudio? {
            checkAccount()
            val variant = "kugou/web/$hash"
            if (variant in rejected.variants) return null
            val reply = get("https://wwwapi.kugou.com/yy/index.php", mapOf(
                "r" to "play/getdata", "hash" to hash.uppercase(Locale.ROOT), "appid" to "1014", "platid" to "4",
                "mid" to mid, "dfid" to "-", "userid" to account["userid"].orEmpty().ifBlank { "0" },
                "token" to account["token"].orEmpty(), "album_id" to track.providerToken.orEmpty(),
                "album_audio_id" to track.mediaMid.orEmpty(),
            ), mapOf("User-Agent" to webUA, "Referer" to "https://www.kugou.com/"))
            return checked(reply, variant)
        }

        private fun checked(response: JSONObject?, variant: String): OfficialAudio? {
            val url = playable(response) ?: return null
            val data = response?.optJSONObject("data") ?: response ?: return null
            val bitrate = bitrateBps(data.first("bitrate", "bit_rate", "Bitrate")?.toLongOrNull())
            return OfficialAudioProbe.remote(url, "https://www.kugou.com/", track.duration, bitrate)?.copy(tierCode = variant)
        }
    }

    private fun playbackParams(hash: String, albumAudio: String?, album: String?,
        account: Map<String, String>, appID: String): Map<String, String> {
        val concept = appID == "3116"
        val user = account["userid"] ?: "0"
        val file = hash.lowercase(Locale.ROOT)
        val keySalt = if (concept) "185672dd44712f60bb1736df5a377e82" else "57ae12eb6890223e355ccfcb74edf70d"
        return mapOf(
            "appid" to appID, "album_id" to album.orEmpty().ifBlank { "0" }, "area_code" to "1",
            "hash" to file, "ssa_flag" to "is_fromtrack", "version" to "11430", "quality" to "128",
            "IsFreePart" to "0", "behavior" to "play", "pid" to if (concept) "411" else "2",
            "pidversion" to "3001", "cmd" to "26", "page_id" to if (concept) "967177915" else "151369488",
            "ppage_id" to if (concept) "356753938,823673182,967485191" else "463467626,350369493,788954147",
            "cdnBackup" to "1", "module" to "", "clientver" to "11430",
            "key" to md5("$file$keySalt$appID$mid$user"),
            "album_audio_id" to (albumAudio?.toLongOrNull() ?: 0).toString(),
        )
    }

    fun download(track: Track, account: Map<String, String>, quality: AudioQuality): DownloadResource {
        if (account["token"].isNullOrBlank()) throw TrackUnavailable()
        val hash = track.id.removePrefix("kugou:").takeIf(hashFormat::matches) ?: throw TrackUnavailable()
        val allowed = AudioQualityPolicy.order(MusicProvider.Kugou, quality, alwaysHighest = false)
        val tier = streamTiers.first { it.first in allowed }.second
        for (appID in listOf("3116", "1005")) {
            val params = playbackParams(hash, track.mediaMid, track.providerToken, account, appID) + ("quality" to tier)
            val envelope = runCatching {
                request("/v5/url", params, router = "trackercdn.kugou.com", account = account, useStandardProfile = appID == "1005")
            }.getOrNull() ?: continue
            downloadResource(envelope, track)?.let { return it }
        }
        throw TrackUnavailable()
    }

    internal fun downloadResource(json: JSONObject, track: Track): DownloadResource? {
        if (!track.id.startsWith("kugou:")) return null
        val data = json.optJSONObject("data") ?: json
        if (json.optInt("status", data.optInt("status")) != 1 ||
            data.optInt("is_free_part", data.optInt("isFreePart", data.optInt("IsFreePart"))) != 0 ||
            !data.isNull("free_part") || !data.isNull("freeTrialInfo")) return null
        val format = data.first("extName", "extname")?.lowercase(Locale.ROOT)
        val bitrate = data.first("bitRate", "bitrate", "bit_rate")?.toDoubleOrNull()
        val quality = data.first("quality", "audio_quality")?.lowercase(Locale.ROOT)
        if (format !in setOf("flac", "wav") &&
            (format !in setOf("mp3", "m4a", "ogg", "aac") ||
                (bitrate?.let { it.isFinite() && it > 0 } != true && quality !in setOf("128", "320", "standard", "exhigh")))) return null
        val duration = data.first("timeLength", "timelength", "time_length")?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0 } ?: return null
        if (track.duration <= 0 || kotlin.math.abs(duration * 1000.0 - track.duration) > maxOf(2000.0, track.duration * 0.03)) return null
        val md5 = data.first("fileHash", "hash")?.takeIf(hashFormat::matches) ?: return null
        val bytes = data.first("fileSize", "filesize")?.toLongOrNull()?.takeIf { it in 1..500_000_000 } ?: return null
        val url = playable(json) ?: return null
        return DownloadResource(url, bytes, md5, "https://www.kugou.com/")
    }

    fun comments(songID: String?, hash: String, cursor: String?): CommentsPage {
        val id = songID?.takeIf { it.toLongOrNull()?.let { value -> value > 0 } == true }
            ?: get("https://wwwapi.kugou.com/yy/index.php",
                mapOf("r" to "play/getdata", "hash" to hash.uppercase(Locale.ROOT), "appid" to "1014", "platid" to "4"),
                mapOf("User-Agent" to webUA)).let { response ->
                (response.optJSONObject("data") ?: response).first("album_audio_id", "audio_id", "mixsongid", "songid")
            }
            ?: throw IOException("此歌曲缺少酷狗评论编号")
        val page = cursor?.toIntOrNull()?.coerceIn(1, 10000) ?: 1
        val code = "fc4be23b4e972707f36b8a828a93ba8a"
        val params = mapOf("mixsongid" to id, "need_show_image" to "1", "p" to page.toString(), "pagesize" to "30",
            "show_classify" to "1", "show_hotword_list" to "1", "extdata" to "0", "code" to code)
        val attempts = listOf(
            { request("/mcomment/v1/cmtlist", params, JSONObject(), router = "mcomment.service.kugou.com", account = emptyMap()) },
            { request("/mcomment/v1/cmtlist", params, router = "mcomment.service.kugou.com", account = emptyMap()) },
            { request("/m.comment.service/v1/cmtlist", params, router = "m.comment.service.kugou.com", account = emptyMap()) },
            { get("https://m.comment.service.kugou.com/index.php",
                mapOf("r" to "commentsv2/getCommentWithLike", "childrenid" to id, "code" to code,
                    "extdata" to "0", "p" to page.toString(), "pagesize" to "30"), mapOf("User-Agent" to webUA)) },
        )
        var emptyResponse: CommentsPage? = null
        for (attempt in attempts) {
            val json = runCatching(attempt).getOrNull() ?: continue
            val data = json.optJSONObject("data") ?: json
            val fields = listOf("commentlist", "comments", "list", "comment", "hot_comment", "hot_comments")
            val groups = listOf(data) + fields.mapNotNull(data::optJSONObject)
            val arrays = groups.flatMap { group -> fields.mapNotNull(group::optJSONArray) }
            val items = arrays.flatMap { it.objects() }
            fun author(item: JSONObject): SongComment.Author? {
                val user = item.optJSONObject("user") ?: item
                return commentAuthor(user.string("userid", "user_id", "uid"),
                    item.string("nick", "nickname", "username", "user_name", "author") ?: user.string("nick", "nickname", "username"),
                    item.string("avatarurl", "avatar_url", "avatar", "user_pic", "headurl")
                        ?: user.string("avatarurl", "avatar_url", "avatar", "user_pic", "headurl"))
            }
            val rows = items.mapNotNull { item ->
                commentRow(item.string("commentid", "comment_id", "id", "cid"), author(item),
                    item.string("content", "comment_content", "commentContent", "text"),
                    item.commentCount("praisenum", "like_count", "liked_count", "likes") ?: 0,
                    item.commentFlag("liked", "is_liked") == true,
                    commentTime(item.string("addtime", "add_time", "time", "timestamp", "created_at")),
                    item.commentReplies("beReplied", "replies", "reply_list") { author(it) }, fallbackName = "酷狗用户")
            }.distinctBy(SongComment::id)
            val total = (groups + json).firstNotNullOfOrNull { it.commentCount("total", "commenttotal", "comment_total") }
            val more = groups.firstNotNullOfOrNull { it.commentFlag("more", "hasMore", "has_more") }
                ?: (total?.let { page * 30L < it } ?: (items.size >= 30))
            if (rows.isNotEmpty()) return CommentsPage(rows, (page + 1).toString().takeIf { page < 10000 && more }, total)
            if (arrays.isNotEmpty()) emptyResponse = CommentsPage(emptyList(), null, total)
        }
        return emptyResponse ?: throw IOException("酷狗评论暂时无法读取")
    }

    fun lyrics(hash: String, albumAudio: String?, duration: Long, keyword: String): TrackLyrics {
        val query = mapOf("ver" to "1", "man" to "no", "client" to "android", "appid" to "1005",
            "clientver" to "20489", "hash" to hash.uppercase(Locale.ROOT), "album_audio_id" to albumAudio.orEmpty().ifBlank { "0" },
            "keyword" to keyword, "duration" to duration.toString(), "lrctxt" to "1")
        var error: IOException? = null
        var responded = false
        var fallback: TrackLyrics? = null
        fun request(path: String, parameters: Map<String, String>): JSONObject? {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            return try {
                get("https://lyrics.kugou.com$path", parameters)
            } catch (failure: IOException) {
                error = failure
                null
            }
        }
        val tried = mutableSetOf<String>()
        for (endpoint in listOf("/v1/search", "/search")) {
            val response = request(endpoint, query) ?: continue
            val candidates = response.rows("candidates").ifEmpty { response.optJSONObject("data")?.rows("candidates").orEmpty() }
            if (candidates.isEmpty()) responded = true
            for (row in candidates.take(4)) {
                val id = row.first("id") ?: continue
                val key = row.first("accesskey") ?: continue
                if (!tried.add(id)) continue
                if (row.first("language") == "纯音乐") {
                    if (fallback == null) fallback = TrackLyrics("", "", "", "", instrumental = true)
                    continue
                }
                val params = mapOf("ver" to "1", "client" to "android", "id" to id, "accesskey" to key, "charset" to "utf8")
                val krc = request("/download", params + ("fmt" to "krc"))
                if (krc != null) responded = true
                val timed = krc?.first("content")?.let { encoded ->
                    try { KugouLyrics.decode(encoded) } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
                }
                if (timed != null && timed.timed.isNotBlank()) return timed
                if (timed != null && timed.original.isNotBlank()) fallback = timed
                if (fallback != null && !fallback.instrumental) continue
                val lrc = request("/download", params + ("fmt" to "lrc"))
                if (lrc != null) responded = true
                val content = lrc?.first("content")?.let { runCatching {
                    Base64.getMimeDecoder().decode(it).toString(Charsets.UTF_8)
                }.getOrNull() }
                if (!content.isNullOrBlank()) fallback = TrackLyrics(content, "", "", "")
            }
            if (fallback != null) break
        }
        if (!responded && fallback == null) error?.let { throw it }
        return fallback ?: TrackLyrics("", "", "", "")
    }

    private fun playable(response: JSONObject?): URI? {
        val envelope = response ?: return null
        val data = envelope.optJSONObject("data") ?: envelope
        val code = envelope.optInt("error_code", envelope.optInt("errcode", envelope.optInt("code")))
        if (code !in listOf(0, 200) || data.optInt("is_free_part", data.optInt("IsFreePart")) != 0) return null
        for (key in listOf("play_url", "url", "src", "play_backup_url", "backup_url")) {
            val list = data.optJSONArray(key)
            if (list != null) for (index in 0 until list.length()) https(list.optString(index))?.let { return it }
            else https(data.first(key))?.let { return it }
        }
        return null
    }

    internal fun track(item: JSONObject): Track? {
        val audio = item.optJSONObject("audio_info")
        val base = item.optJSONObject("base")
        val album = item.optJSONObject("album_info") ?: item.optJSONObject("albuminfo")
        val hash = item.first("hash", "Hash", "file_hash", "FileHash", "audio_hash", "hash_128")?.takeIf(hashFormat::matches)
            ?: audio?.first("hash_128", "hash")?.takeIf(hashFormat::matches)
            ?: return null
        val catalogName = item.first("name")
        val collectionFilename = catalogName?.takeIf { item.has("singerinfo") && " - " in it }
        val name = (item.first("filename", "FileName") ?: collectionFilename).orEmpty().split(" - ", limit = 2)
        val title = item.first("songname", "song_name", "SongName", "OriSongName", "title", "audio_name")
            ?: catalogName?.takeUnless { it == collectionFilename }
            ?: base?.first("audio_name") ?: name.last().takeIf(String::isNotBlank)
            ?: return null
        val artist = item.first("singername", "singer_name", "SingerName", "author_name", "artist", "h5_author_name")
            ?: base?.first("author_name")
            ?: item.rows("authors", "singerinfo").mapNotNull { it.first("author_name", "name", "singername") }
                .joinToString(" / ").takeIf(String::isNotEmpty)
            ?: name.first().takeIf { name.size == 2 }.orEmpty()
        val duration = item.first("timelength", "time_length", "timelen", "timeLen", "duration", "interval")?.toLongOrNull() ?: 0L
        val durationMs = audio?.first("duration", "duration_128", "timelength")?.toLongOrNull()
            ?: item.first("Duration")?.toLongOrNull()?.times(1000)
            ?: if (duration > 1000) duration else duration * 1000
        val artwork = item.first("pic", "img", "image", "cover", "album_sizable_cover", "sizable_cover")
            ?: album?.first("sizable_cover", "cover") ?: item.optJSONObject("trans_param")?.first("union_cover")
        val artistLinks = item.rows("authors", "singerinfo").mapNotNull { row ->
            val name = row.first("author_name", "name", "singername") ?: return@mapNotNull null
            TrackArtist(name, row.first("author_id", "singerid", "id")?.toLongOrNull() ?: 0L)
        }
        val trans = item.optJSONObject("trans_param")
        val qualityHashes = listOf(
            AudioQuality.Standard to listOf(audio?.first("hash_128"), item.first("128hash", "hash_128"), trans?.first("ogg_128_hash"), hash),
            AudioQuality.Extra to listOf(audio?.first("hash_320"), item.first("320hash", "HQFileHash", "HQHash"), trans?.first("ogg_320_hash")),
            AudioQuality.Lossless to listOf(audio?.first("hash_flac"), item.first("sqhash", "SQFileHash", "flac_hash", "SQHash"), trans?.first("sqhash")),
            AudioQuality.HiRes to listOf(audio?.first("hash_high"), item.first("hrhash", "high_hash", "ResFileHash", "HiResHash"), trans?.first("high_hash")),
        ).mapNotNull { (tier, values) ->
            values.firstOrNull { it != null && hashFormat.matches(it) }?.let { tier.wire to it.lowercase(Locale.ROOT) }
        }.toMap()
        return Track("kugou:${hash.lowercase(Locale.ROOT)}", title, artist,
            item.first("album_name", "albumname", "AlbumName", "album") ?: album?.first("album_name", "name").orEmpty(),
            https(artwork?.replace("{size}", "300"))?.toASCIIString(),
            durationMs,
            mediaMid = item.first("album_audio_id", "AlbumAudioID") ?: base?.first("album_audio_id")
                ?: item.first("audio_id", "mixsongid"),
            providerToken = item.first("album_id", "albumid", "AlbumID") ?: base?.first("album_id"),
            providerSongID = item.first("mixsongid", "MixSongID", "mix_song_id"), qualityHashes = qualityHashes,
            artists = artistLinks, isrc = item.first("isrc", "ISRC") ?: audio?.first("isrc", "ISRC"))
    }

    private fun request(
        path: String, query: Map<String, String>, body: JSONObject? = null,
        host: String = "https://gateway.kugou.com", router: String? = null,
        useStandardProfile: Boolean = false, useWebProfile: Boolean = false,
        account: Map<String, String> = credentials, kgTid: String? = null,
    ): JSONObject {
        val bodyText = body?.toString().orEmpty()
        val time = (System.currentTimeMillis() / 1000).toString()
        val params = mapOf("mid" to mid, "dfid" to "-", "uuid" to "-", "clienttime" to time,
            "appid" to if (useStandardProfile) "1005" else "3116",
            "clientver" to if (useStandardProfile) "20489" else "11440") + account.filterKeys {
            it == "userid" || it == "token"
        } + query
        val salt = if (useWebProfile) webSalt else if (useStandardProfile) standardSalt else androidSalt
        val key = params.toSortedMap().entries.joinToString("") { "${it.key}=${it.value}" }
        val headers = mutableMapOf("User-Agent" to if (useWebProfile) webUA else mobileUA,
            "mid" to mid, "dfid" to "-", "clienttime" to time, "kg-rc" to "1", "kg-thash" to "5d816a0", "kg-rec" to "1",
            "kg-rf" to "B9EDA08A64250DEFFBCADDEE00F8F25F")
        if (router != null) headers["x-router"] = router
        if (kgTid != null) headers["kg-tid"] = kgTid
        return get(host + path, params + ("signature" to md5("$salt$key$bodyText$salt")), headers, bodyText)
    }

    private fun get(
        endpoint: String, query: Map<String, String>, headers: Map<String, String> = emptyMap(), body: String = "",
    ): JSONObject = JSONObject(getText(endpoint, query, headers, body))

    private fun getText(
        endpoint: String, query: Map<String, String> = emptyMap(), headers: Map<String, String> = emptyMap(), body: String = "",
    ): String {
        val url = if (query.isEmpty()) endpoint else "$endpoint?${form(query)}"
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", mobileUA)
            headers.forEach(connection::setRequestProperty)
            if (body.isNotEmpty()) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            if (status != 200) throw IOException("酷狗音乐请求失败（HTTP $status）")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun https(url: String?): URI? = url?.let { runCatching {
        URI(it.replaceFirst("http://", "https://"))
    }.getOrNull() }?.takeIf { it.scheme == "https" && it.host != null && it.userInfo == null }

    private fun md5(text: String): String = MessageDigest.getInstance("MD5").digest(text.toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun form(query: Map<String, String>) = query.entries.joinToString("&") {
        "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
    }

    private fun JSONObject.first(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key -> if (isNull(key)) null else optString(key).takeIf(String::isNotBlank) }

    private fun JSONObject.rows(vararg keys: String): List<JSONObject> {
        val array = keys.firstNotNullOfOrNull(::optJSONArray) ?: return emptyList()
        return (0 until array.length()).mapNotNull(array::optJSONObject)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Endpoint and module selection adapted from Coda v0.1.4's HomeDiscovery and provider APIs.
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate

internal enum class NeteaseHomeRegion(val label: String, val id: Int) {
    All("全部", 0), Chinese("华语", 7), Western("欧美", 96), Japanese("日本", 8), Korean("韩国", 16),
}

internal object NeteaseDiscovery {
    private data class Snapshot(val cookies: Map<String, String>, val expires: Long, val slots: Map<DiscoveryFeed, DiscoveryState>)
    private var snapshot: Snapshot? = null

    @Synchronized
    fun home(cookies: Map<String, String>, refresh: Boolean): Map<DiscoveryFeed, DiscoveryState> {
        val now = System.currentTimeMillis()
        snapshot?.takeIf { !refresh && it.cookies == cookies && it.expires > now }?.let { return it.slots }
        val slots = parseHome(Netease.request("/homepage/block/page", JSONObject().put("refresh", refresh), cookies))
        snapshot = Snapshot(cookies, now + 5 * 60_000, slots)
        return slots
    }

    fun parseHome(payload: JSONObject): Map<DiscoveryFeed, DiscoveryState> {
        val blocks = payload.optJSONObject("data")?.optJSONArray("blocks") ?: throw IOException("网易云首页模块响应不完整")
        val result = linkedMapOf<DiscoveryFeed, DiscoveryState>()
        fun title(ui: JSONObject?, field: String) = ui?.optJSONObject(field)?.string("title")
        for (block in blocks.objects()) {
            val ui = block.optJSONObject("uiElement")
            val items = block.optJSONArray("creatives").objects()
            val label = (title(ui, "subTitle") ?: title(ui, "mainTitle")
                ?: title(items.firstOrNull()?.optJSONObject("uiElement"), "mainTitle")).orEmpty().filterNot(Char::isWhitespace)
            val code = block.optString("blockCode").uppercase()
            val slot = when {
                code == "HOMEPAGE_BLOCK_PLAYLIST_RCMD" || label == "推荐歌单" -> DiscoveryFeed.Playlists
                label.contains("最近的热门歌曲") || label.contains("分地区热门") -> DiscoveryFeed.Regional
                label.contains("近期云村热播") || label.contains("近期热播") || code == "HOMEPAGE_BLOCK_STYLE_RCMD" -> DiscoveryFeed.Trending
                else -> continue
            }
            if (slot != DiscoveryFeed.Regional && slot in result) continue
            val previous = result[slot]
            val tracks = mutableListOf<Track>()
            val playlists = mutableListOf<CatalogEntry>()
            for (resource in items.flatMap { it.optJSONArray("resources").objects() }) {
                if (!resource.optBoolean("valid", true)) continue
                val type = resource.optString("resourceType").lowercase()
                val info = resource.optJSONObject("resourceExtInfo")
                val element = resource.optJSONObject("uiElement")
                if (type == "song") {
                    val song = info?.optJSONObject("songData") ?: info?.optJSONObject("song")
                    song?.let { runCatching { Track.fromNetease(it) }.getOrNull() }
                        ?.takeIf { it.id.toLongOrNull()?.let { id -> id > 0 } == true && it.title.isNotBlank() }?.let(tracks::add)
                } else if (type == "list" || type == "playlist") {
                    val id = resource.optLong("resourceId").takeIf { it > 0 } ?: continue
                    val name = title(element, "mainTitle") ?: continue
                    playlists += CatalogEntry(id, name, title(element, "subTitle").orEmpty(),
                        element?.optJSONObject("image")?.string("imageUrl"), CatalogKind.Playlists,
                        playCount = info?.optLong("playCount") ?: 0L)
                }
            }
            if (playlists.isNotEmpty()) result[slot] = DiscoveryState(entries = (previous?.entries.orEmpty() + playlists).distinctBy(CatalogEntry::id))
            else if (tracks.isNotEmpty() && previous?.entries.isNullOrEmpty()) {
                result[slot] = DiscoveryState(tracks = (previous?.tracks.orEmpty() + tracks).distinctBy(Track::id))
            }
        }
        return result
    }

    fun recommendedPlaylists(cookies: Map<String, String>): List<CatalogEntry> {
        if (cookies.isNotEmpty()) {
            val personalized = Netease.entries(Netease.request("/v1/discovery/recommend/resource", JSONObject(), cookies)
                .optJSONArray("recommend"), CatalogKind.Playlists)
            if (personalized.isNotEmpty()) return personalized
        }
        return Netease.recommended(cookies)
    }

    fun topSongs(area: Int, cookies: Map<String, String>): List<Track> =
        Netease.tracks(Netease.request("/v1/discovery/new/songs", JSONObject().put("areaId", area).put("total", true),
            cookies).optJSONArray("data"))

    fun newAlbums(offset: Int, area: String = "ALL", limit: Int = 30): CatalogPage {
        val albums = Netease.request("/album/new", JSONObject().put("area", area).put("limit", limit).put("offset", offset)
            .put("total", true)).optJSONArray("albums") ?: throw IOException("网易云新碟响应不完整")
        return CatalogPage(Netease.entries(albums, CatalogKind.Albums),
            (offset + albums.length()).toString().takeIf { albums.length() == limit })
    }

    fun topArtists(): List<CatalogEntry> = Netease.entries(Netease.request("/toplist/artist",
        JSONObject().put("type", 1).put("limit", 100).put("offset", 0).put("total", true))
        .optJSONObject("list")?.optJSONArray("artists"), CatalogKind.Artists)

    fun similarArtists(id: Long): List<CatalogEntry> = Netease.entries(Netease.request("/discovery/simiArtist",
        JSONObject().put("artistid", id)).optJSONArray("artists"), CatalogKind.Artists)

    fun similarSongs(track: Track) = similarSongs(track.id.toLong(), 30, Netease.session)

    fun similarSongs(id: Long, limit: Int, cookies: Map<String, String>): List<Track> =
        Netease.tracks(Netease.request("/v1/discovery/simiSong",
            JSONObject().put("songid", id).put("limit", limit).put("offset", 0), cookies)
            .optJSONArray("songs") ?: throw IOException("网易云相似歌曲响应不完整"))

    fun interleave(groups: List<List<Track>>, excluding: Set<String>, limit: Int = 36): List<Track> {
        val seen = excluding.toMutableSet()
        return buildList {
            for (index in 0 until (groups.maxOfOrNull(List<Track>::size) ?: 0)) {
                for (group in groups) {
                    val track = group.getOrNull(index) ?: continue
                    if (seen.add(track.id)) add(track)
                    if (size == limit) return@buildList
                }
            }
        }
    }

    fun dislike(track: Track, cookies: Map<String, String>): Track {
        val replacement = Netease.request("/v2/discovery/recommend/dislike", JSONObject().put("resId", track.id.toLong())
            .put("resType", 4).put("sceneType", 1), cookies).optJSONObject("data")
            ?: throw IOException("网易云没有返回替换歌曲")
        return Track.fromNetease(replacement).takeIf { it.id.toLong() > 0 && it.title.isNotBlank() }
            ?: throw IOException("网易云返回的替换歌曲无效")
    }

    fun trash(track: Track, cookies: Map<String, String>) {
        Netease.request("/radio/trash/add", JSONObject().put("alg", "RT").put("songId", track.id).put("time", "25"), cookies)
    }

    fun heartbeat(id: Long, playlist: CatalogEntry, cookies: Map<String, String>): List<Track> {
        val response = Netease.request("/playmode/intelligence/list", JSONObject().put("songId", id).put("type", "fromPlayOne")
            .put("playlistId", playlist.id).put("startMusicId", id).put("count", 1), cookies)
        val tracks = JSONArray()
        response.optJSONArray("data").objects().mapNotNull { it.optJSONObject("songInfo") }.forEach(tracks::put)
        return Netease.tracks(tracks)
    }
}

internal data class QQPlaylistCategory(val id: Int, val title: String)

internal object QQDiscovery {
    fun playlists(): List<CatalogEntry> {
        val request = JSONObject().put("From", 0).put("Size", 30)
        val personalized = runCatching {
            val module = "music.playlist.PlaylistSquare"
            val data = if (QQMusic.credentials.isEmpty()) QQMusic.publicOperation(module, "GetRecommendFeed", request)
                else QQMusic.accountOperation(module, "GetRecommendFeed", request)
            data.optJSONArray("List").objects().mapNotNull { it.optJSONObject("Playlist")?.let(::feedEntry) }
        }.getOrNull()
        if (!personalized.isNullOrEmpty()) return personalized.distinctBy(CatalogEntry::id)
        val hot = runCatching { websitePlaylists() }.getOrNull()
        if (!hot.isNullOrEmpty()) return hot
        val fallback = QQMusic.publicOperation("music.srfDissInfo.RecommendPlaylist", "GetRecommendPlaylist",
            JSONObject(mapOf("uin" to 0, "lastDissid" to 0, "songtype" to 1, "scene" to 0)))
        return fallback.optJSONArray("v_playlist").objects().mapNotNull { QQLibrary.playlistEntry(it) }.distinctBy(CatalogEntry::id).take(30)
    }

    private fun websitePlaylists(): List<CatalogEntry> {
        val connection = URI("https://y.qq.com/").toURL().openConnection() as HttpURLConnection
        val html = try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 QQMusic/9.0.5")
            connection.setRequestProperty("Referer", "https://y.qq.com/")
            if (connection.responseCode != 200) throw IOException("QQ 音乐首页读取失败")
            connection.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(8192)
                buildString {
                    while (length < 4_194_304) {
                        val count = reader.read(buffer, 0, buffer.size)
                        if (count < 0) break
                        append(buffer, 0, count)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        val lists = parseWebsitePlaylists(html)
        if (lists.isEmpty()) return lists
        val cover = runCatching {
            QQMusic.get("https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg",
                mapOf("type" to "1", "json" to "1", "utf8" to "1", "onlysong" to "0", "new_format" to "1",
                    "disstid" to lists.joinToString(",") { it.id.toString() }, "loginUin" to "0", "hostUin" to "0",
                    "format" to "json", "platform" to "yqq.json", "needNewCode" to "0"), referer = "https://y.qq.com/")
                .optJSONArray("cdlist").objects().associate { it.optLong("disstid", it.optLong("dissid")) to QQLibrary.qqImage(it.string("logo", "coveradurl")) }
        }.getOrDefault(emptyMap())
        return lists.map { item -> cover[item.id]?.let { item.copy(artwork = it) } ?: item }
    }

    internal fun parseWebsitePlaylists(html: String): List<CatalogEntry> {
        val marker = html.indexOf("__INITIAL_DATA__")
        val start = if (marker < 0) -1 else html.indexOf('{', marker)
        var end = -1
        if (start >= 0) {
            var quoted = false
            var escaped = false
            var depth = 0
            for (index in start until html.length) {
                val char = html[index]
                when {
                    escaped -> escaped = false
                    char == '\\' && quoted -> escaped = true
                    char == '"' -> quoted = !quoted
                    !quoted && char in "{}[]" -> {
                        depth += if (char in "{[") 1 else -1
                        if (depth > 80) break
                        if (depth == 0) {
                            end = index + 1
                            break
                        }
                    }
                }
            }
        }
        fun find(value: Any?): JSONArray? = when (value) {
            is JSONObject -> value.optJSONArray("hotRecommend")?.takeIf { it.length() > 0 }
                ?: value.keys().asSequence().firstNotNullOfOrNull { find(value.opt(it)) }
            is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { find(value.opt(it)) }
            else -> null
        }
        val root = if (end > start) runCatching { JSONObject(html.substring(start, end)) }.getOrNull() else null
        val lists = find(root).objects().mapNotNull { QQLibrary.playlistEntry(it) }.distinctBy(CatalogEntry::id)
        if (lists.isNotEmpty()) return lists.take(30)
        val pattern = Regex(""""imgurl"\s*:\s*"([^"]+)".*?"dissname"\s*:\s*"([^"]*)".*?"listennum"\s*:\s*(\d+).*?"dissid"\s*:\s*(\d+)""",
            RegexOption.DOT_MATCHES_ALL)
        return pattern.findAll(html).take(60).mapNotNull {
            val (image, name, plays, id) = it.destructured
            val decoded = runCatching { JSONObject("""{"name":"$name","cover":"$image"}""") }.getOrNull() ?: return@mapNotNull null
            QQLibrary.playlistEntry(decoded.put("dissid", id).put("listennum", plays))
        }.distinctBy(CatalogEntry::id).take(30).toList()
    }

    fun categories(): List<QQPlaylistCategory> {
        val data = QQMusic.publicOperation("music.web_category_svr", "get_hot_category", JSONObject().put("qq", ""))
        return data.optJSONArray("category").objects().flatMap { it.optJSONArray("items").objects() }.mapNotNull {
            val id = it.optInt("item_id").takeIf { id -> id > 0 } ?: return@mapNotNull null
            val title = it.string("item_name") ?: return@mapNotNull null
            QQPlaylistCategory(id, title)
        }.distinctBy(QQPlaylistCategory::id)
    }

    fun category(id: Int, page: Int): CatalogPage {
        val data = QQMusic.publicOperation("music.playlist.PlayListCategory", "get_category_content",
            JSONObject().put("caller", "0").put("category_id", id).put("page", page).put("size", 25).put("use_page", 1))
        val content = data.optJSONObject("content")
        val rows = content?.optJSONArray("v_item")
        if (data.optInt("retcode") != 0 || content == null || rows == null) throw IOException("QQ 音乐歌单分类响应不完整")
        return CatalogPage(rows.objects().mapNotNull(::feedEntry), (page + 1).toString().takeIf {
            rows.length() > 0 && (page + 1) * 25 < content.optInt("total_cnt")
        })
    }

    private fun feedEntry(row: JSONObject): CatalogEntry? {
        val basic = row.optJSONObject("basic") ?: return null
        val cover = basic.optJSONObject("cover")?.string("default_url", "big_url", "medium_url", "small_url")
        return QQLibrary.playlistEntry(basic)?.let { if (cover == null) it else it.copy(artwork = QQLibrary.qqImage(cover)) }
    }

    fun newSongs(): List<Track> = songs(QQMusic.publicOperation("newsong.NewSongServer", "get_new_song_info",
        JSONObject().put("type", 5)), "songlist")

    fun trending(preferAccount: Boolean = true): List<Track> {
        if (preferAccount && QQMusic.credentials.isNotEmpty()) return guessYouLike()
        val charts = listOf(26L, 27L, 62L).flatMap { id ->
            runCatching {
                QQMusic.tracks(QQMusic.get("https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg",
                    mapOf("format" to "json", "page" to "detail", "type" to "top", "topid" to id.toString(),
                        "song_begin" to "0", "song_num" to "10")).optJSONArray("songlist"))
            }.getOrDefault(emptyList())
        }.distinctBy(Track::id)
        if (charts.isEmpty()) throw IOException("QQ 音乐无法读取热歌")
        return charts.toMutableList().apply {
            var state = LocalDate.now().dayOfYear.toULong() * 2654435761uL
            for (index in 0 until lastIndex) {
                val bound = (size - index).toULong()
                val threshold = (0uL - bound) % bound
                do {
                    state = state * 6364136223846793005uL + 1442695040888963407uL
                } while (state * bound < threshold)
                val low = (state and 0xffffffffuL) * bound
                val high = (state shr 32) * bound + (low shr 32)
                java.util.Collections.swap(this, index, index + (high shr 32).toInt())
            }
        }.take(30)
    }

    fun radios(): List<CatalogEntry> {
        val credential = QQCredential.parse(QQMusic.credentials) ?: return emptyList()
        val data = QQMusic.accountOperation("pf.radiosvr", "GetRadiolist", JSONObject().put("uin", credential.id))
        return data.optJSONArray("radio_list").objects().flatMap { it.optJSONArray("list").objects() }.mapNotNull {
            val id = it.optLong("id").takeIf { id -> id > 0 } ?: return@mapNotNull null
            CatalogEntry(id, it.string("title") ?: return@mapNotNull null, "", QQLibrary.qqImage(it.string("pic_url")),
                CatalogKind.Playlists, MusicProvider.QQ, isRadio = true)
        }.distinctBy(CatalogEntry::id)
    }

    fun radioTracks(id: Long): List<Track> = if (id == 99L) guessYouLike() else
        songs(QQMusic.accountOperation("pf.radiosvr", "GetRadiosonglist", JSONObject().put("id", id).put("firstplay", 0).put("num", 9)),
            "track_list")

    fun daily(): List<Track> = songs(QQMusic.accountOperation("music.srfDissInfo.aiDissInfo", "uniform_get_Dissinfo",
        JSONObject().put("dirid", 202).put("optype", 3).put("tag", 1).put("userinfo", 0).put("pic_dpi", 300)), "songlist")

    fun radar(page: Int): Pair<List<Track>, Boolean> {
        val data = QQMusic.accountOperation("music.recommend.TrackRelationServer", "GetRadarSong",
            JSONObject().put("Page", page).put("ReqType", 0).put("FavSongs", JSONArray()).put("EntranceSongs", JSONArray()))
        val rows = JSONArray()
        data.optJSONArray("VecSongs").objects().mapNotNull { it.optJSONObject("Track") }.forEach(rows::put)
        return QQMusic.tracks(rows) to data.optBoolean("HasMore")
    }

    fun guessYouLike(pool: String? = null): List<Track> {
        val params = JSONObject().put("id", 99).put("num", if (pool == null) 15 else 5)
        if (pool == null) params.put("firstplay", 1) else params.put("ext", JSONObject().put("scene_id", pool))
        return songs(QQMusic.accountOperation("music.radioProxy.MbTrackRadioSvr", "get_radio_track", params), "tracks")
    }

    fun similarSongs(id: Long, account: Map<String, String>, limit: Int = 20): List<Track> {
        val data = QQMusic.accountOperation("music.recommend.TrackRelationServer", "GetSimilarSongs", JSONObject().put("songid", id), account)
        val rows = JSONArray()
        data.optJSONArray("vecSongNew").objects().flatMap { it.optJSONArray("songs").objects() }
            .mapNotNull { it.optJSONObject("track") }.forEach(rows::put)
        return QQMusic.tracks(rows).take(limit)
    }

    fun topArtists(): List<CatalogEntry> {
        val data = QQMusic.publicOperation("music.musichallSinger.SingerList", "GetSingerListIndex",
            JSONObject(mapOf("area" to -100, "sex" to -100, "genre" to -100, "index" to -100, "sin" to 0, "cur_page" to 1)))
        return data.optJSONArray("singerlist").objects().mapNotNull {
            artist(it.string("singer_mid"), it.string("singer_name"), it.string("singer_pic"))
        }
    }

    fun similarArtists(entry: CatalogEntry): List<CatalogEntry> {
        val mid = entry.remoteKey ?: return emptyList()
        val data = QQMusic.publicOperation("music.SimilarSingerSvr", "GetSimilarSingerList",
            JSONObject().put("singerMid", mid).put("number", 10))
        return data.optJSONArray("singerlist").objects().mapNotNull {
            artist(it.string("singerMid"), it.string("singerName"), it.string("singerPic"))
        }
    }

    fun newAlbums(offset: Int, area: Int = 1, limit: Int = 30): CatalogPage {
        val data = QQMusic.publicOperation("newalbum.NewAlbumServer", "get_new_album_info",
            JSONObject().put("area", area).put("sin", 0).put("start", offset).put("num", limit))
        val rows = data.optJSONArray("albums") ?: throw IOException("QQ 音乐新碟响应不完整")
        val items = rows.objects().mapNotNull {
            val mid = it.string("mid") ?: return@mapNotNull null
            val name = it.string("name") ?: return@mapNotNull null
            val artists = it.optJSONArray("singers").objects().mapNotNull { row -> row.string("name") }
            CatalogEntry(mid.hashCode().toLong(), name, artists.joinToString(" / "),
                "https://y.gtimg.cn/music/photo_new/T002R300x300M000$mid.jpg", CatalogKind.Albums, MusicProvider.QQ,
                remoteKey = mid, trackCount = it.optJSONObject("ex")?.optInt("track_nums") ?: 0)
        }
        return CatalogPage(items, (offset + rows.length()).toString().takeIf { rows.length() == limit })
    }

    private fun artist(mid: String?, name: String?, image: String?): CatalogEntry? {
        if (mid == null || name == null) return null
        return CatalogEntry(mid.hashCode().toLong(), name, "", QQLibrary.qqImage(image)
            ?: "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg", CatalogKind.Artists, MusicProvider.QQ, remoteKey = mid)
    }

    private fun songs(payload: JSONObject, name: String): List<Track> =
        QQMusic.tracks(payload.optJSONArray(name) ?: throw IOException("QQ 音乐推荐响应不完整"))
}

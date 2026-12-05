// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda's QishuiMusicAPI.swift and QishuiPlayback.swift.
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

internal object Qishui {
    private const val pc = "https://api.qishui.com"
    private const val app = "https://beta-luna.douyin.com"
    private const val browser = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
    private val chartQuery = mapOf("aid" to "386088", "app_name" to "luna_pc", "device_platform" to "windows",
        "version_code" to "30030000", "region" to "cn")
    private val mediaDomains = setOf("douyin.com", "qishui.com", "douyinvod.com", "bytedance.com", "bytedance.net",
        "bytecdn.cn", "bytecdntp.com", "snssdk.com", "byted.org", "bytevcloud.com")
    private val knownCharts = listOf(
        Triple(7036274230471712007L, "热歌榜", "tos-cn-i-b829550vbb/discover-mix-tophits"),
        Triple(7060812597884869927L, "新歌榜", "tos-cn-i-b829550vbb/discover-mix-newcharts"),
        Triple(7061475546400005410L, "欧美榜", "tos-cn-i-b829550vbb/discover-mix-ushits"),
        Triple(7415959718721494311L, "音乐人歌曲榜", "tos-cn-v-2774c002/o8FQKiQQBxHWa2hzsBNAgYOX6iEHEAibADAbfB"),
    ).map { (id, title, cover) ->
        CatalogEntry(id, title, "", "https://p3-luna.douyinpic.com/img/$cover~tplv-b829550vbb-resize:960:960.png",
            CatalogKind.Playlists, MusicProvider.Qishui, isChart = true)
    }

    @Volatile var credentials: Map<String, String> = emptyMap()
        set(value) {
            val changed = !hasSameSession(value)
            field = value
            if (changed) ThirdPartyServices.accountChanged()
        }

    internal fun hasSameSession(account: Map<String, String>): Boolean =
        qishuiSessionIdentity(credentials) == qishuiSessionIdentity(account)

    private const val keywordAgent = "LunaPC/3.3.0(359450208)"
    private val keywordQuery = mapOf("aid" to "386088", "app_name" to "luna_pc",
        "device_platform" to "windows", "version_code" to "30030000")

    fun searchKeywords(query: String): List<SearchKeyword> {
        val hot = query.isBlank()
        val path = if (hot) "/luna/suggest-words/default" else "/luna/pc/sug"
        val parameters = if (hot) keywordQuery else keywordQuery + mapOf(
            "q" to query, "sug_scene" to "main", "sug_search_id" to UUID.randomUUID().toString(),
        )
        return keywordRows(get("$pc$path", parameters, agent = keywordAgent))
    }

    private data class SearchCursor(val keyword: String, val kind: CatalogKind, val page: Int)
    private val searchCursors = object : LinkedHashMap<SearchCursor, String>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SearchCursor, String>?) = size > 256
    }

    fun searchCatalog(keyword: String, kind: CatalogKind, page: Int): CatalogResults {
        val entity = when (kind) {
            CatalogKind.Songs -> "track"
            CatalogKind.Albums -> "album"
            CatalogKind.Artists -> "artist"
            CatalogKind.Playlists -> "playlist"
        }
        var cursor = synchronized(searchCursors) { searchCursors[SearchCursor(keyword, kind, page)] } ?: "0"
        if (page == 0) cursor = "0"
        var position = if (cursor == "0") 0 else page
        val visited = mutableSetOf<String>()
        while (position <= page && position < 200 && visited.add(cursor)) {
            val body = QishuiSigner.client.search(entity, keyword, cursor)
            if (!body.has("result_groups")) throw IOException("汽水音乐搜索响应不完整")
            val groups = body.rows("result_groups")
            val pagination = groups.firstOrNull { it.qishuiFlag("has_more") } ?: groups.firstOrNull()
            val nextCursor = pagination?.string("next_cursor") ?: body.string("next_cursor", "cursor")
            val more = if (pagination?.has("has_more") == true) pagination.qishuiFlag("has_more") else body.qishuiFlag("has_more")
            val next = (position + 1).takeIf { more && nextCursor != null && nextCursor != cursor && it < 200 }
            if (next != null) synchronized(searchCursors) {
                searchCursors[SearchCursor(keyword, kind, next)] = requireNotNull(nextCursor)
            }
            if (position == page) return searchPage(groups, entity, kind, next)
            if (next == null) break
            cursor = requireNotNull(nextCursor)
            position = next
        }
        return CatalogResults()
    }

    internal fun searchPage(groups: List<JSONObject>, entity: String, kind: CatalogKind, next: Int?): CatalogResults {
        val objects = groups.flatMap { it.rows("data") }.mapNotNull {
            val resource = it.optJSONObject("entity") ?: it
            if (kind == CatalogKind.Songs) resource.optJSONObject("track_wrapper")?.optJSONObject("track")
                ?: resource.optJSONObject("track") else resource.optJSONObject(entity)
        }
        if (kind == CatalogKind.Songs) return CatalogResults(tracks = objects.mapNotNull(::song), nextOffset = next)
        return CatalogResults(entries = objects.mapNotNull { catalogEntry(it, kind) }, nextOffset = next)
    }

    internal fun catalogEntry(item: JSONObject, kind: CatalogKind): CatalogEntry? {
        if (kind == CatalogKind.Playlists) return playlistEntry(item)
        val id = item.string("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val title = item.string("public_title", "title", "name", "simple_display_name") ?: return null
        val credit = item.rows("artists").mapNotNull { it.string("name", "simple_display_name") }.joinToString(" / ")
        val art = image(item.opt("url_cover") ?: item.opt("cover_url") ?: item.opt("url_avatar") ?: item.opt("avatar_url"))
        val date = item.optLong("release_date").let { if (it in 1..9_999_999_999L) it * 1000 else it }
        return CatalogEntry(id, title, credit, art, kind, MusicProvider.Qishui, remoteKey = id.toString(),
            trackCount = item.optInt("count_tracks", item.optInt("track_count")), releaseTime = date)
    }

    internal fun playlistEntry(item: JSONObject, account: String? = null): CatalogEntry? {
        val id = item.string("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val title = item.string("public_title", "title", "name") ?: return null
        val creator = item.optJSONObject("owner") ?: item.optJSONObject("creator")
        val owner = creator?.string("id", "user_id") ?: item.string("owner_id", "creator_id")
        val type = item.optInt("type", item.optInt("playlist_type"))
        return CatalogEntry(id, title, creator?.string("nickname", "name").orEmpty(),
            image(item.opt("url_cover") ?: item.opt("cover_url")), CatalogKind.Playlists, MusicProvider.Qishui,
            remoteKey = id.toString(), providerSource = type, owned = account != null && (account == owner || item.qishuiFlag("is_owner")),
            likedList = type == 1, trackCount = item.optInt("count_tracks", item.optInt("track_count")))
    }

    internal fun keywordRows(body: JSONObject): List<SearchKeyword> = buildList {
        val payload = body.opt("sugs") ?: body.opt("suggest_words") ?: body.opt("data") ?: body
        SearchKeywords.visitObjects(payload, onText = { if (it.length <= 100) add(SearchKeyword(it)) }) { row ->
            val word = row.string("suggestion", "keyword", "word", "query", "sug", "text", "content",
                "display_text", "show_word", "title")?.takeIf { it.length <= 100 }
            if (word != null) add(keyword(row, word))
            word != null
        }
    }

    private fun keyword(row: JSONObject, word: String): SearchKeyword {
        val entity = row.optJSONObject("entity")
        val type = row.string("content_type", "type")
        val itemType = type ?: listOf("track", "artist", "album", "playlist").firstOrNull { entity?.has(it) == true }
        val item = itemType?.let { entity?.optJSONObject(it) }
        val remoteID = item?.string("id") ?: row.string("group_id").takeIf { entity == null }
        val id = remoteID?.toLongOrNull()?.takeIf { it > 0 } ?: return SearchKeyword(word)
        val name = item?.string("name", "title") ?: word
        if (itemType == "track") {
            return SearchKeyword(word, track = song(item) ?: Track("qishui:$id", name, ""))
        }
        val kind = when (itemType) {
            "artist" -> CatalogKind.Artists
            "album" -> CatalogKind.Albums
            "playlist" -> CatalogKind.Playlists
            else -> return SearchKeyword(word)
        }
        val subtitle = item?.rows("artists").orEmpty().mapNotNull { it.string("name", "simple_display_name") }
            .joinToString(" / ")
        val artwork = image(item?.opt("url_cover") ?: item?.opt("cover_url"))
        return SearchKeyword(word, collection = CatalogEntry(id, name, subtitle, artwork, kind,
            MusicProvider.Qishui, remoteKey = id.toString()))
    }

    fun charts(): List<CatalogEntry> {
        val body = runCatching { get("$pc/luna/pc/discover", chartQuery, payload = JSONObject()) }.getOrNull()
        val discovered = body?.rows("blocks").orEmpty().filter { it.text("type") == "discover_top_song_list" }
            .flatMap { it.rows("inner_block") }.mapNotNull { item ->
                val id = item.text("inner_block_id")?.toLongOrNull() ?: return@mapNotNull null
                val title = item.text("title") ?: return@mapNotNull null
                val art = knownCharts.firstOrNull { it.id == id }?.artwork
                CatalogEntry(id, title, "", art, CatalogKind.Playlists, MusicProvider.Qishui, isChart = true)
            }
        return (discovered + knownCharts).distinctBy(CatalogEntry::id)
    }

    fun collection(entry: CatalogEntry): List<Track> {
        if (entry.kind == CatalogKind.Artists || entry.kind == CatalogKind.Albums) return publicDetail(entry)
        if (entry.isChart) {
            val chart = get("$pc/luna/pc/charts/${entry.id}", chartQuery).optJSONObject("chart")
                ?: throw IOException("无法读取汽水排行榜")
            return chart.rows("track_ranks").mapNotNull { song(it.optJSONObject("track")) }.distinctBy(Track::id)
        }
        val session = credentials
        return try {
            loadPlaylist(entry, session, desktop = true)
        } catch (expired: QishuiSessionExpired) {
            throw expired
        } catch (_: IOException) {
            checkAudioRequest()
            if (!hasSameSession(session)) throw SignerConfigurationChanged()
            loadPlaylist(entry, session, desktop = false)
        }
    }

    private fun loadPlaylist(entry: CatalogEntry, session: Map<String, String>, desktop: Boolean): List<Track> {
        val result = linkedMapOf<String, Track>()
        val visited = mutableSetOf("")
        val id = entry.remoteKey ?: entry.id.toString()
        var cursor = ""
        repeat(200) {
            checkAudioRequest()
            if (!hasSameSession(session)) throw SignerConfigurationChanged()
            val body = if (desktop) officialRequest("/luna/pc/playlist/detail",
                mapOf("playlist_id" to id, "cursor" to cursor, "count" to "50"), session)
                else get("$app/luna/playlist/detail", emptyMap(), account = session,
                    payload = JSONObject().put("playlist_id", id).put("playlist_type", entry.providerSource)
                        .put("cursor", cursor).put("count", 50))
            if (!hasSameSession(session)) throw SignerConfigurationChanged()
            val page = body.optJSONObject("data") ?: body
            val rows = page.optJSONArray("media_resources")
            val more = page.qishuiFlag("has_more")
            val total = page.optJSONObject("playlist")?.optInt("count_tracks", -1) ?: -1
            if (rows == null && (more || total != 0 && (cursor.isEmpty() || result.isEmpty()))) {
                throw IOException("汽水歌单响应不完整")
            }
            val resources = rows.objects()
            resources.mapNotNull(::resourceSong).forEach { result.putIfAbsent(it.id, it) }
            if (!more) {
                val videoOnly = resources.any {
                    val element = it.optJSONObject("entity") ?: it
                    element.has("video") || element.has("ugc_video")
                }
                if (result.isEmpty() && total > 0 && !videoOnly) throw IOException("汽水歌单未返回曲目")
                return result.values.toList()
            }
            cursor = page.string("next_cursor")?.takeIf(visited::add) ?: throw IOException("汽水歌单分页未推进")
        }
        throw IOException("汽水歌单超出分页限制")
    }

    internal fun resourceSong(resource: JSONObject): Track? {
        val entity = resource.optJSONObject("entity") ?: resource
        return song(entity.optJSONObject("track_wrapper")?.optJSONObject("track") ?: entity.optJSONObject("track"))
    }

    private fun publicDetail(entry: CatalogEntry): List<Track> {
        val artist = entry.kind == CatalogKind.Artists
        val folder = if (artist) "artists" else "albums"
        val response = get("$pc/luna/pc/$folder/${entry.id}", mapOf("aid" to "386088"), agent = keywordAgent)
        val rows = response.optJSONArray(if (artist) "hot_tracks" else "tracks")
        if (rows == null && (!artist || response.optJSONObject("artist_info") == null)) {
            throw IOException("无法读取汽水${entry.kind.label}曲目")
        }
        val album = response.optJSONObject("album_info")
        val tracks = rows.objects().mapNotNull(::song).map { track ->
            if (album == null || track.album.isNotBlank()) track
            else track.copy(album = album.string("name").orEmpty(),
                artwork = track.artwork ?: image(album.opt("url_cover") ?: album.opt("cover_url")))
        }
        if (!artist || tracks.size >= 50) return tracks.distinctBy(Track::id)
        val more = runCatching {
            get("$pc/luna/pc/artists/${entry.id}/tracks", mapOf("aid" to "386088", "cursor" to "", "count" to "50"),
                agent = keywordAgent).rows("tracks").mapNotNull(::song)
        }.getOrDefault(emptyList())
        return (tracks + more).distinctBy(Track::id).take(50)
    }

    fun artistAlbumPage(entry: CatalogEntry, cursor: String): CatalogPage {
        val body = get("$pc/luna/pc/artists/${entry.id}/albums", mapOf("aid" to "386088", "cursor" to cursor, "count" to "50"),
            agent = keywordAgent)
        return parseArtistAlbumPage(entry, cursor, body)
    }

    internal fun parseArtistAlbumPage(entry: CatalogEntry, cursor: String, body: JSONObject): CatalogPage {
        val returnedCursor = body.text("next_cursor")
        val status = body.optJSONObject("status_info")
        if (!body.has("albums") && status != null && status.optInt("status_code") == 0 && body.optInt("status_code") == 0 &&
            !body.qishuiFlag("has_more") && (returnedCursor == null || returnedCursor == "0" || returnedCursor == cursor)) {
            return CatalogPage(emptyList())
        }
        val albums = body.optJSONArray("albums") ?: throw IOException("汽水音乐专辑列表响应不完整")
        val entries = albums.objects().mapNotNull { row ->
            val id = row.string("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val name = row.string("name", "title") ?: return@mapNotNull null
            val date = row.optLong("release_date")
            CatalogEntry(id, name, entry.title, image(row.opt("url_cover") ?: row.opt("cover_url")), CatalogKind.Albums,
                MusicProvider.Qishui, remoteKey = id.toString(), trackCount = row.optInt("count_tracks"),
                releaseTime = if (date in 1 until 10_000_000_000L) date * 1000 else date)
        }.distinctBy(CatalogEntry::id)
        val next = returnedCursor?.takeIf {
            it != "0" && it != cursor && albums.length() > 0 && (!body.has("has_more") || body.qishuiFlag("has_more"))
        }
        return CatalogPage(entries, next)
    }

    fun account(session: Map<String, String>): Pair<Map<String, String>, List<CatalogEntry>> {
        val profile = profile(session)
        return profile to playlists(profile)
    }

    fun profile(session: Map<String, String>): Map<String, String> {
        require(validToken(session["sessionid"]))
        var rotated = emptyMap<String, String>()
        val result = get("$pc/luna/pc/me", mapOf("aid" to "386088"), account = session, onCookies = { cookies ->
            rotated = profileCookieUpdates(cookies)
        })
        val user = result.optJSONObject("my_info") ?: result.optJSONObject("user_info") ?: result.optJSONObject("user")
            ?: result.optJSONObject("me") ?: result
        val id = user.text("id") ?: user.text("user_id") ?: throw QishuiSessionExpired()
        val storedID = session["userid"]
        if (storedID != null && storedID != id) throw IOException("汽水账号与导入凭证不一致")
        val account = buildMap {
            put("userid", id)
            putAll(qishuiLoginCredentials(qishuiCookies(session) + rotated) ?: throw QishuiSessionExpired())
            user.opt("is_vip")?.takeUnless { it == JSONObject.NULL }?.let { put("is_vip", it.toString()) }
            put("nickname", user.text("nickname") ?: user.text("name") ?: "汽水音乐账号")
            val avatar = sequenceOf("medium_avatar_url", "large_avatar_url", "avatar_url", "avatar_medium",
                "avatar_larger", "avatar_large", "thumb_avatar_url", "avatar_thumb", "url_avatar", "avatar")
                .firstNotNullOfOrNull { image(user.opt(it)) }
            avatar?.let { put("avatar", it) }
        }
        return account
    }

    fun playlists(session: Map<String, String>): List<CatalogEntry> {
        val result = mutableListOf<CatalogEntry>()
        val visited = mutableSetOf<String>()
        var cursor = ""
        repeat(200) {
            val body = get("$pc/luna/pc/me/playlist", mapOf(
                "aid" to "386088", "iid" to "27960026095955", "version_code" to "30020100",
                "cursor" to cursor, "count" to "50",
            ), account = session)
            if (body.optJSONArray("playlists") == null &&
                (body.qishuiFlag("has_more") || !QishuiLibrary.success(body))) throw IOException("汽水歌单未返回列表")
            result += body.rows("playlists").mapNotNull { playlistEntry(it, session["userid"]) }
            if (!body.qishuiFlag("has_more")) return result.distinctBy(CatalogEntry::id)
            cursor = body.text("next_cursor") ?: throw IOException("汽水歌单分页数据不完整")
            if (!visited.add(cursor)) throw IOException("汽水歌单分页未推进")
        }
        throw IOException("汽水歌单超出分页限制")
    }

    internal fun appendRecentPlay(track: Track, session: Map<String, String>) {
        require(track.playbackProvider == MusicProvider.Qishui)
        val id = track.id.substringAfter(':').takeIf { it.matches(Regex("[0-9]{1,20}")) } ?: throw TrackUnavailable()
        if (!hasSameSession(session) || !validToken(session["sessionid"])) throw SignerConfigurationChanged()
        val response = officialRequest("/luna/pc/me/recently-played-media",
            mapOf("iid" to "27960026095955"), session,
            JSONObject().put("media", JSONArray().put(JSONObject().put("id", id).put("type", "track"))))
        if (!QishuiLibrary.success(response)) throw IOException("汽水音乐未确认播放记录")
    }

    fun recentPlays(session: Map<String, String>): List<ListeningEntry> {
        if (!validToken(session["sessionid"])) throw IOException("请登录汽水音乐")
        val seen = mutableSetOf<String>()
        val cursors = mutableSetOf<String>()
        val plays = mutableListOf<ListeningEntry>()
        var cursor = ""
        repeat(20) {
            if (!cursors.add(cursor)) throw IOException("汽水历史记录分页无效")
            val response = get("$pc/luna/pc/me/recently-played-media", mapOf(
                "aid" to "386088", "iid" to "27960026095955", "version_code" to "30030000",
                "device_platform" to "windows", "cursor" to cursor, "count" to "50", "media_type" to "track", "scene" to "",
            ), agent = "LunaPC/3.3.0(359450208)", account = session)
            val rows = response.optJSONArray("media")
            val more = response.qishuiFlag("has_more")
            if (rows == null && (more || response.optInt("total_num") != 0 || !response.text("next_cursor").isNullOrEmpty())) {
                throw IOException("汽水历史记录格式无法识别")
            }
            for (row in rows.objects()) {
                val time = playedAtMillis(row.optDouble("play_start_timestamp")) ?: continue
                val entity = row.optJSONObject("entity") ?: row
                val track = song(entity.optJSONObject("track_wrapper")?.optJSONObject("track") ?: entity.optJSONObject("track"))
                    ?: continue
                if (seen.add(track.id)) plays += ListeningEntry(track, playedAtMillis = time)
                if (plays.size == 100) return plays
            }
            if (!more) return plays
            cursor = response.text("next_cursor") ?: throw IOException("汽水历史记录分页无效")
        }
        return plays
    }

    fun comments(id: String, hot: Boolean, cursor: String?, cookies: Map<String, String> = credentials): CommentsPage {
        val body = get("$pc/luna/pc/comments", mapOf("aid" to "386088", "group_id" to id, "group_type" to "0",
            "count" to "20", "cursor" to cursor.orEmpty(), "sort_type" to (if (hot) "hot" else "time"),
            "image_strategy" to "2"), account = cookies)
        val total = body.commentCount("count")
        val more = body.qishuiFlag("has_more")
        val comments = body.optJSONArray("comments")
        if (comments == null && (total != 0 || more)) throw IOException("汽水评论暂时无法读取")
        val next = body.string("cursor")?.takeIf { it != cursor }
        if (more && next == null) throw IOException("汽水评论分页无效")
        fun author(user: JSONObject?): SongComment.Author? {
            val avatar = listOf("thumb_avatar_url", "medium_avatar_url").firstNotNullOfOrNull { key ->
                val value = user?.opt(key)
                commentAvatar(when (value) {
                    is String -> value
                    is JSONArray -> value.optString(0)
                    else -> image(value, size = 96)
                })
            }
            return commentAuthor(user?.string("id"), user?.string("nickname"), avatar)
        }
        val items = comments.objects()
        val rows = items.mapNotNull { item ->
            commentRow(item.string("id"), author(item.optJSONObject("user")), item.string("content"),
                item.commentCount("count_digged") ?: 0, item.qishuiFlag("user_digged"), commentTime(item.string("time_created")),
                item.commentReplies("beReplied", "reply_comments", "replies") { author(it.optJSONObject("user")) },
                fallbackName = "汽水音乐用户")
        }
        return CommentsPage(rows, next.takeIf { more }, total)
    }

    fun lyrics(id: String): TrackLyrics {
        var original = ""
        var translation = ""
        for (endpoint in listOf(true, false)) {
            val body = runCatching { trackInfo(id, endpoint) }.getOrNull() ?: continue
            val seo = body.optJSONObject("seo_track")
            val payloads = listOfNotNull(body.optJSONObject("lyric"), seo?.optJSONObject("lyric"), track(body)?.optJSONObject("lyric"))
            if (original.isBlank()) original = payloads.firstNotNullOfOrNull { it.text("content") }.orEmpty()
            if (translation.isBlank()) translation = payloads.firstNotNullOfOrNull {
                it.optJSONObject("translations")?.text("cn") ?: it.optJSONObject("lang_translations")
                    ?.optJSONObject("CHINESE")?.text("content")
            }.orEmpty()
            if (original.isNotBlank() && translation.isNotBlank()) break
        }
        return adaptLyrics(original, translation)
    }

    internal fun adaptLyrics(content: String, translation: String): TrackLyrics {
        val krc = KugouLyrics.parse(content)
        return krc.copy(
            original = listOf(content, krc.original).filter(String::isNotBlank).joinToString("\n"),
            translation = translation.ifBlank { krc.translation },
        )
    }

    // Public song entities from the existing search suggestions. Fetch track
    // details when the suggestion only supplies an ID and display name.
    internal fun lyricSearch(keyword: String): List<Track> = searchKeywords(keyword)
        .mapNotNull(SearchKeyword::track).distinctBy(Track::id).take(4).map { hit ->
            if (hit.artist.isNotBlank() && hit.duration > 0) hit
            else runCatching { song(track(trackInfo(hit.id.substringAfter(':'), true))) }.getOrNull() ?: hit
        }

    internal fun playbackTrackInfo(id: String, session: Map<String, String>): JSONObject =
        QishuiSigner.client.request("/luna/pc/track_v2", account = session, payload = JSONObject()
            .put("track_id", id).put("media_type", "track")
            .put("queue_type", "favorite_track_playlist").put("scene_name", "library"))

    internal fun playbackResources(
        id: String, body: JSONObject, expectedDuration: Long, signed: Boolean,
        fetchPlayerInfo: (URI) -> JSONObject = { http(it, browser) },
    ): List<QishuiStream> {
        val track = track(body) ?: throw TrackUnavailable("汽水接口未返回歌曲身份")
        if (track.string("id") != id) throw TrackUnavailable("汽水接口返回了不同歌曲")
        val player = body.optJSONObject("track_player") ?: body.optJSONObject("seo_track")?.optJSONObject("track_player")
            ?: throw TrackUnavailable("汽水音乐未提供播放资源")
        val full = track.optLong("duration", track.optLong("duration_ms")).takeIf { it > 0 } ?: expectedDuration
        if (expectedDuration > 0 && !PlaybackDuration.matches(expectedDuration, full)) throw TrackUnavailable("汽水歌曲时长不符")
        val expires = player.optLong("expire_at")
        if (full <= 0 || expires > 0 && expires <= System.currentTimeMillis() / 1000) throw TrackUnavailable()
        if (isRestricted(track, full) || isRestricted(player, full)) throw TrackUnavailable("汽水音乐仅提供试听或无整曲权益")
        val result = mutableListOf<QishuiStream>()
        var model = player.opt("video_model")
        repeat(3) { if (model is String) model = runCatching { JSONTokener(model as String).nextValue() }.getOrNull() }
        collectStreams(model, 0, null, full, result, 0)
        if (result.isEmpty()) {
            val address = mediaURI(player.text("url_player_info"))
            if (address != null) {
                val external = fetchPlayerInfo(address)
                val envelope = external.optJSONObject("Result") ?: external.optJSONObject("result")
                val data = envelope?.optJSONObject("Data") ?: envelope?.optJSONObject("data")
                val streams = data?.opt("PlayInfoList") ?: data?.opt("play_info_list")
                collectStreams(streams, 0, null, full, result, 0)
            }
        }
        val allowed = result.filter { it.playAuth == null || signed }.distinctBy(QishuiStream::url)
        if (allowed.isEmpty()) throw TrackUnavailable("汽水音乐没有可核验的整曲资源")
        return allowed
    }

    private fun isRestricted(row: JSONObject, full: Long): Boolean {
        val range = row.optJSONObject("playable_range")
        if (listOf("is_preview", "preview_only", "is_trial").any { row.qishuiFlag(it) }) return true
        if (listOf("can_play", "playable").any { row.has(it) && !row.isNull(it) && !row.qishuiFlag(it) }) return true
        val start = range?.optLong("start", range.optLong("start_ms")) ?: 0L
        val playable = range?.optLong("duration", range.optLong("duration_ms")) ?: 0L
        val end = range?.optLong("end", range.optLong("end_ms")) ?: 0L
        return start != 0L || playable > 0 && playable < full - minOf(1000, full / 20) ||
            end > 0 && end < full - minOf(1000, full / 20)
    }

    private fun collectStreams(
        node: Any?, inheritedDuration: Long, inheritedAuth: String?, full: Long,
        result: MutableList<QishuiStream>, depth: Int,
    ) {
        if (depth >= 12 || result.size >= 40) return
        if (node is JSONArray) {
            for (index in 0 until node.length()) collectStreams(node.opt(index), inheritedDuration, inheritedAuth, full, result, depth + 1)
            return
        }
        if (node !is JSONObject || isRestricted(node, full)) return
        val meta = node.optJSONObject("video_meta")
        val expiry = node.optLong("expire_at")
        if (expiry > 0 && expiry <= System.currentTimeMillis() / 1000) return
        val time = number(node, "video_duration", "duration", "Duration") ?: meta?.optDouble("duration")?.takeIf { it.isFinite() }
        val milliseconds = number(node, "duration_ms", "durationMS")
        val duration = when {
            milliseconds != null && milliseconds > 0 -> milliseconds.toLong()
            time != null && time > 0 -> if (time >= 1_000) time.toLong() else (time * 1_000).toLong()
            else -> inheritedDuration
        }
        val ownAuth = authKeys.firstNotNullOfOrNull { node.text(it) } ?: listOf("encrypt_info", "EncryptInfo", "encryptInfo")
            .firstNotNullOfOrNull { name -> node.optJSONObject(name)?.let { item -> authKeys.firstNotNullOfOrNull { item.text(it) } } }
            ?: inheritedAuth
        if (duration > 0 && kotlin.math.abs(duration - full) <= minOf(1000, full / 20)) {
            val rate = (number(node, "bitrate", "Bitrate", "BitRate") ?: meta?.optDouble("bitrate") ?: 0.0).toLong()
            val size = (number(node, "size", "Size", "FileSize", "file_size") ?: meta?.optDouble("size"))?.toLong()?.takeIf { it > 0 }
            val format = (node.string("codec_type", "format", "Format", "codec", "Codec", "vtype")
                ?: meta?.string("codec_type", "format"))?.lowercase()
            val name = (node.string("quality", "Quality", "definition", "Definition", "gear_des_key")
                ?: meta?.string("quality"))?.lowercase().orEmpty()
            val quality = when {
                format in setOf("flac", "alac", "wav") -> if (node.optInt("sample_rate") > 48_000 || node.optInt("bit_depth") > 16)
                    AudioQuality.HiRes else AudioQuality.Lossless
                "highest" in name -> AudioQuality.Extra
                "higher" in name -> AudioQuality.Higher
                else -> (bitrateBps(rate) ?: estimatedBitrate(size, duration))?.let(AudioHeader::lossyTier)
            }
            val url = addresses.firstNotNullOfOrNull { key -> mediaURI(node.text(key)) }
            if (url != null) result += QishuiStream(url, rate, ownAuth, quality, size, duration)
        }
        node.keys().forEach { collectStreams(node.opt(it), duration, ownAuth, full, result, depth + 1) }
    }

    internal fun trackInfo(id: String, fromPC: Boolean, session: Map<String, String> = credentials): JSONObject {
        require(id.matches(Regex("[0-9]{1,20}")))
        val query = mapOf("track_id" to id, "device_platform" to "web")
        return if (fromPC) get("$pc/luna/pc/track_v2", query + mapOf("media_type" to "track", "aid" to "386088",
            "channel" to "pc_web"), agent = browser, account = session)
        else get("$app/luna/h5/seo_track", query, agent = browser, account = session)
    }

    private fun track(body: JSONObject) = sequenceOf(body.optJSONObject("track"), body.optJSONObject("track_info"),
        body.optJSONObject("seo_track")?.optJSONObject("track")).firstOrNull { it?.string("id") != null }

    private fun song(track: JSONObject?): Track? {
        val id = track?.text("id") ?: return null
        val title = track.text("name") ?: return null
        val album = track.optJSONObject("album")
        val artists = track.rows("artists").mapNotNull { item ->
            val name = item.text("name") ?: item.text("simple_display_name")
                ?: item.optJSONObject("user_info")?.text("nickname") ?: return@mapNotNull null
            TrackArtist(name, item.text("id")?.toLongOrNull() ?: 0L)
        }
        return Track("qishui:$id", title, artists.joinToString(" / ", transform = TrackArtist::name), album?.optString("name").orEmpty(),
            image(album?.opt("url_cover") ?: album?.opt("cover_url") ?: track.opt("url_cover") ?: track.opt("cover_url")),
            track.optLong("duration", track.optLong("duration_ms")), albumId = album?.text("id")?.toLongOrNull(), artists = artists,
            isrc = track.text("isrc"))
    }

    internal fun image(value: Any?, size: Int = 960): String? {
        if (value is String) return value.takeIf { it.startsWith("https://") }
        if (value !is JSONObject) return null
        val path = value.text("uri")
        val template = value.text("template_prefix")
        if (path != null && template != null && !path.contains("://")) {
            return "https://p3-luna.douyinpic.com/img/$path~$template-resize:$size:$size.png"
        }
        val first = value.optJSONArray("urls")?.optString(0)?.takeIf { it.startsWith("https://") }
            ?: value.text("url")?.takeIf { it.startsWith("https://") }
        return if (first != null && path != null && first.endsWith('/') && !first.contains(path)) first + path else first
    }

    internal fun decodeResponse(body: String): JSONObject {
        if (body.isBlank()) throw IOException("汽水音乐返回空响应")
        return try { JSONObject(body) } catch (_: org.json.JSONException) { throw IOException("汽水音乐响应格式无效") }
    }

    internal fun profileCookieUpdates(headers: List<String>): Map<String, String> {
        val cookies = headers.flatMap { runCatching { java.net.HttpCookie.parse(it) }.getOrDefault(emptyList()) }
            .filter { it.name in qishuiCookieNames && it.maxAge != 0L && validToken(it.value) }.associate { it.name to it.value }
        val token = cookies["sessionid"] ?: cookies["sessionid_ss"] ?: return cookies
        return cookies + ("sessionid" to token)
    }

    internal fun validToken(value: String?) = value != null && value.length in 1..4096 &&
        value.all { it.code in 33..126 && it !in ";," }

    private fun mediaURI(value: String?): URI? = value?.let { runCatching { URI(it) }.getOrNull() }?.takeIf {
        val host = it.host?.lowercase(Locale.ROOT).orEmpty()
        it.scheme == "https" && it.userInfo == null && mediaDomains.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    internal fun officialRequest(path: String, query: Map<String, String>, session: Map<String, String> = emptyMap(),
        payload: JSONObject? = null): JSONObject {
        require(path.startsWith("/luna/") && path.matches(Regex("[/a-zA-Z0-9_-]+")))
        return get("$pc$path", keywordQuery + query, keywordAgent, session, payload)
    }

    private fun get(
        address: String, query: Map<String, String>, agent: String = "LunaPC/3.0.0(290101097)",
        account: Map<String, String> = emptyMap(), payload: JSONObject? = null,
        onCookies: ((List<String>) -> Unit)? = null,
    ): JSONObject {
        val encoded = query.entries.sortedBy { it.key }.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        return http(URI("$address?$encoded"), agent, payload, account, onCookies)
    }

    private fun http(uri: URI, agent: String, payload: JSONObject? = null, session: Map<String, String> = emptyMap(),
        onCookies: ((List<String>) -> Unit)? = null): JSONObject {
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", agent)
            connection.setRequestProperty("Accept", "application/json")
            val authenticated = validToken(session["sessionid"])
            if (authenticated && uri.scheme == "https" && uri.host in listOf("api.qishui.com", "beta-luna.douyin.com")) {
                connection.setRequestProperty("Cookie", qishuiCookieHeader(qishuiCookies(session)))
            }
            if (payload != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(payload.toString().toByteArray()) }
            }
            val status = connection.responseCode
            if (status == 401 && authenticated) throw QishuiSessionExpired()
            if (status !in 200..299) throw IOException("汽水音乐请求失败（HTTP $status）")
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                val text = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    checkAudioRequest()
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (text.length + size > 4 * 1024 * 1024) throw IOException("汽水音乐响应过大")
                    text.append(buffer, 0, size)
                }
                decodeResponse(text.toString())
            }
            val statusInfo = body.optJSONObject("status_info")
            val code = statusInfo?.optInt("status_code") ?: body.optInt("status_code")
            if (authenticated && code == 1000016) throw QishuiSessionExpired()
            if (code != 0) throw IOException("汽水音乐请求失败（$code）")
            if (onCookies != null && uri.host == "api.qishui.com" && uri.path == "/luna/pc/me") {
                onCookies(connection.headerFields.entries.firstOrNull { it.key.equals("set-cookie", true) }?.value.orEmpty())
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun number(objectValue: JSONObject, vararg keys: String) =
        keys.firstNotNullOfOrNull { objectValue.optDouble(it).takeIf { value -> value.isFinite() } }

    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)
    private fun JSONObject.rows(key: String): List<JSONObject> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull(array::optJSONObject)
    }

    private val authKeys = listOf("play_auth", "PlayAuth", "spade_a", "SpadeA", "spadeA")
    private val addresses = listOf("main_url", "main_play_url", "MainPlayUrl", "MainUrl", "url", "backup_url",
        "backup_play_url", "BackupPlayUrl", "BackupUrl", "backup_url_1")
}

private val qishuiCookieNames = setOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt",
    "uid_tt_ss", "ssid_ucp_v1", "session_tlb_tag", "passport_csrf_token", "passport_csrf_token_default")

private fun qishuiCookies(credentials: Map<String, String>): Map<String, String> {
    val saved = credentials["cookie"].orEmpty().split(';').mapNotNull { entry ->
        val key = entry.substringBefore('=').trim()
        val value = entry.substringAfter('=', "").trim()
        if (key in qishuiCookieNames && Qishui.validToken(value)) key to value else null
    }.toMap()
    return saved + credentials.filter { (name, value) -> name in qishuiCookieNames && Qishui.validToken(value) }
}

private fun qishuiCookieHeader(cookies: Map<String, String>) =
    cookies.toSortedMap().entries.joinToString("; ") { "${it.key}=${it.value}" }

internal fun qishuiLoginCredentials(cookies: Map<String, String>): Map<String, String>? {
    val filtered = qishuiCookies(cookies)
    val token = filtered["sessionid"] ?: filtered["sessionid_ss"] ?: return null
    val extra = qishuiCookieHeader(filtered - "sessionid")
    return if (extra.isEmpty()) mapOf("sessionid" to token) else mapOf("sessionid" to token, "cookie" to extra)
}

internal fun qishuiSessionIdentity(credentials: Map<String, String>) =
    credentials["userid"] to qishuiCookieHeader(qishuiCookies(credentials))

internal fun JSONObject.qishuiFlag(key: String): Boolean = optString(key) in listOf("true", "1")

internal fun readQishuiTransfer(text: CharSequence?): Map<String, String> {
    if (text == null || text.length !in 1..1_000_000) throw IOException("剪贴板中没有有效的 Coda 登录数据")
    val data = try { JSONObject(text.toString()) } catch (error: org.json.JSONException) {
        throw IOException("剪贴板中没有有效的 Coda 登录数据")
    }
    val accounts = data.optJSONArray("accounts")
    if (data.optString("format") != "coda-login" || data.optInt("version") != 1 ||
        accounts == null || accounts.length() !in 1..100
    ) throw IOException("不支持的 Coda 登录数据")
    val matching = (0 until accounts.length()).mapNotNull(accounts::optJSONObject).filter {
        it.optString("provider") == "qishui"
    }
    val account = matching.singleOrNull() ?: throw IOException(
        if (matching.isEmpty()) "登录数据中没有汽水账号" else "请一次导入一个汽水账号",
    )
    val credentials = account.optJSONObject("credentials") ?: throw IOException("汽水凭证无效")
    val uid = account.optString("userID")
    val session = credentials.optString("sessionid")
    if (uid.isBlank() || account.optString("id") != "qishui:$uid" ||
        credentials.optString("userid") != uid || !Qishui.validToken(session)
    ) throw IOException("汽水凭证中的账号不一致")
    val imported = mapOf("sessionid" to session, "cookie" to credentials.optString("cookie"))
    return requireNotNull(qishuiLoginCredentials(imported)) + ("userid" to uid)
}

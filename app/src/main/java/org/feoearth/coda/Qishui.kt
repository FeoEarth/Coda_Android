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
            val body = QishuiSearchTransport.fetch(entity, keyword, cursor)
            if (!body.has("result_groups")) throw IOException("汽水音乐搜索响应不完整")
            val groups = body.rows("result_groups")
            val pagination = groups.firstOrNull { it.flag("has_more") } ?: groups.firstOrNull()
            val nextCursor = pagination?.string("next_cursor") ?: body.string("next_cursor", "cursor")
            val more = if (pagination?.has("has_more") == true) pagination.flag("has_more") else body.flag("has_more")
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
        val cards = objects.mapNotNull { item ->
            val id = item.string("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val title = item.string("public_title", "title", "name", "simple_display_name") ?: return@mapNotNull null
            val credit = item.rows("artists").mapNotNull { it.string("name", "simple_display_name") }.joinToString(" / ")
            val art = image(item.opt("url_cover") ?: item.opt("cover_url") ?: item.opt("url_avatar") ?: item.opt("avatar_url"))
            val date = item.optLong("release_date").let { if (it in 1..9_999_999_999L) it * 1000 else it }
            CatalogEntry(id, title, credit, art, kind, MusicProvider.Qishui, remoteKey = id.toString(),
                providerSource = item.optInt("type", item.optInt("playlist_type")),
                trackCount = item.optInt("count_tracks", item.optInt("track_count")), releaseTime = date)
        }
        return CatalogResults(entries = cards, nextOffset = next)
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
        val result = mutableListOf<Track>()
        val visited = mutableSetOf<String>()
        var cursor = ""
        repeat(200) {
            val parameters = chartQuery + mapOf("playlist_id" to entry.id.toString(), "cursor" to cursor, "count" to "50")
            val body = get("$pc/luna/pc/playlist/detail", parameters, account = session)
            val page = body.optJSONObject("data") ?: body
            result += page.rows("media_resources").mapNotNull { resource ->
                val entity = resource.optJSONObject("entity") ?: resource
                song(entity.optJSONObject("track_wrapper")?.optJSONObject("track") ?: entity.optJSONObject("track"))
            }
            if (!page.flag("has_more")) return result.distinctBy(Track::id)
            cursor = page.text("next_cursor") ?: throw IOException("汽水歌单分页数据不完整")
            if (!visited.add(cursor)) throw IOException("汽水歌单分页未推进")
        }
        throw IOException("汽水歌单超出分页限制")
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
            !body.flag("has_more") && (returnedCursor == null || returnedCursor == "0" || returnedCursor == cursor)) {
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
            it != "0" && it != cursor && albums.length() > 0 && (!body.has("has_more") || body.flag("has_more"))
        }
        return CatalogPage(entries, next)
    }

    fun account(session: Map<String, String>): Pair<Map<String, String>, List<CatalogEntry>> {
        val profile = profile(session)
        return profile to playlists(profile)
    }

    fun profile(session: Map<String, String>): Map<String, String> {
        require(validToken(session["sessionid"]))
        val result = get("$pc/luna/pc/me", mapOf("aid" to "386088"), account = session)
        val user = result.optJSONObject("my_info") ?: result.optJSONObject("user_info") ?: result.optJSONObject("user")
            ?: result.optJSONObject("me") ?: result
        val id = user.text("id") ?: user.text("user_id") ?: throw IOException("汽水账号已失效")
        val storedID = session["userid"]
        if (storedID != null && storedID != id) throw IOException("汽水账号与导入凭证不一致")
        val account = buildMap {
            put("userid", id)
            put("sessionid", session["sessionid"].orEmpty())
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
            result += body.rows("playlists").mapNotNull { item ->
                val id = item.text("id")?.toLongOrNull() ?: return@mapNotNull null
                val title = item.text("public_title") ?: item.text("title") ?: item.text("name") ?: return@mapNotNull null
                CatalogEntry(id, title, "", image(item.opt("url_cover") ?: item.opt("cover_url")), CatalogKind.Playlists,
                    MusicProvider.Qishui, remoteKey = id.toString(), likedList = item.optInt("type", item.optInt("playlist_type")) == 1,
                    trackCount = item.optInt("count_tracks"))
            }
            if (!body.flag("has_more")) return result.distinctBy(CatalogEntry::id)
            cursor = body.text("next_cursor") ?: throw IOException("汽水歌单分页数据不完整")
            if (!visited.add(cursor)) throw IOException("汽水歌单分页未推进")
        }
        throw IOException("汽水歌单超出分页限制")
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
            val more = response.flag("has_more")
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
        val more = body.flag("has_more")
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
                item.commentCount("count_digged") ?: 0, item.flag("user_digged"), commentTime(item.string("time_created")),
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

    fun stream(id: String): URI = resolveStream(id) { resource, _ ->
        if (resource.playAuth == null) resource.url else throw TrackUnavailable()
    }

    fun resolveStream(id: String, prepare: (QishuiStream, Map<String, String>) -> URI): URI =
        audioResource(id, null, prepare).url

    fun audioResource(
        id: String, requested: AudioQuality?, prepare: (QishuiStream, Map<String, String>) -> URI,
        highest: Boolean = requested == null, rejected: RejectedAudio = RejectedAudio(), duration: Long = 0,
    ): OfficialAudio {
        val session = credentials
        val order = AudioQualityPolicy.order(MusicProvider.Qishui, requested ?: AudioQuality.Standard, highest)
        val candidates = AudioCandidates(order, rejected)
        val resources = playbackBatches(id, session).flatten().distinctBy(QishuiStream::url).toList()
            .sortedWith(compareBy<QishuiStream> { order.indexOf(it.quality).takeIf { rank -> rank >= 0 } ?: order.size }
                .thenBy { it.playAuth != null }.thenByDescending(QishuiStream::bitrate))
        for (resource in resources.take(12)) {
            checkAudioRequest()
            if (credentials != session) throw TrackUnavailable("汽水音乐账号已切换")
            val variant = "qishui/${resource.url.rawPath}"
            if (variant in rejected.variants) continue
            val media = candidates.tryResource {
                val probed = inspect(resource, duration) ?: return@tryResource null
                if (probed.quality != null && probed.quality !in order || probed.specification?.hasDecoder() == false) {
                    return@tryResource null
                }
                if (!rejected.accepts(probed)) return@tryResource null
                val url = prepare(resource, session)
                if (url.scheme == "file") OfficialAudioProbe.local(url, duration)?.copy(tierCode = variant, fileId = probed.fileId)
                else probed.copy(url = url)
            }
            candidates.offer(media, fallback = resource.playAuth == null &&
                resource.quality in setOf(null, AudioQuality.Standard))
            if (candidates.canStop(order.first())) break
        }
        if (credentials != session) throw TrackUnavailable("汽水音乐账号已切换")
        return candidates.result()
    }

    fun qualityOptions(id: String, duration: Long): List<DetectedQuality> {
        val account = credentials
        val media = playbackBatches(id, account).flatten().distinctBy(QishuiStream::url).take(12).mapNotNull {
            checkAudioRequest()
            inspect(it, duration)
        }.toList()
        if (credentials != account) throw TrackUnavailable("汽水音乐账号已切换")
        return media.qualityOptions()
    }

    private fun inspect(resource: QishuiStream, duration: Long): OfficialAudio? =
        OfficialAudioProbe.remote(resource.url, "https://qishui.douyin.com/", duration, bitrateBps(resource.bitrate))
            ?.copy(fileId = resource.url.rawPath, tierCode = "qishui/${resource.url.rawPath}")

    private fun playbackBatches(id: String, session: Map<String, String>): Sequence<List<QishuiStream>> = sequence {
        fun allowed(items: List<QishuiStream>) = items.filter { it.playAuth == null || validToken(session["sessionid"]) }
        for (fromPC in listOf(true, false)) {
            if (credentials != session || Thread.currentThread().isInterrupted) break
            val body = runCatching { trackInfo(id, fromPC, session) }.getOrNull() ?: continue
            val track = track(body) ?: continue
            val player = body.optJSONObject("track_player") ?: body.optJSONObject("seo_track")?.optJSONObject("track_player")
                ?: continue
            val direct = runCatching { playable(track, player) }.getOrDefault(emptyList())
            if (direct.isNotEmpty()) yield(allowed(direct))
            val playerLink = mediaURI(player.text("url_player_info")) ?: continue
            val external = runCatching { http(playerLink, browser) }.getOrNull() ?: continue
            val result = external.optJSONObject("Result") ?: external.optJSONObject("result") ?: continue
            val data = result.optJSONObject("Data") ?: result.optJSONObject("data") ?: continue
            val streams = data.opt("PlayInfoList") ?: data.opt("play_info_list")
            yield(allowed(runCatching { playable(track, JSONObject().put("video_model", streams)) }.getOrDefault(emptyList())))
        }
        if (credentials != session) throw TrackUnavailable()
    }

    private fun playable(track: JSONObject, player: JSONObject): List<QishuiStream> {
        val full = track.optLong("duration")
        val expires = player.optLong("expire_at")
        if (full <= 0 || expires > 0 && expires <= System.currentTimeMillis() / 1000) return emptyList()
        val range = track.optJSONObject("playable_range")
        val granted = range?.optLong("duration") ?: 0L
        if ((range?.optLong("start") ?: 0L) != 0L || granted > 0 && granted < full - 1000L) return emptyList()
        var model = player.opt("video_model")
        repeat(3) { if (model is String) model = JSONTokener(model as String).nextValue() }
        val matches = mutableListOf<QishuiStream>()
        collectStreams(model, 0L, null, full, matches, 0)
        return matches.distinctBy { it.url }.sortedWith(compareBy<QishuiStream> { it.playAuth != null }
            .thenByDescending { it.bitrate })
    }

    private fun collectStreams(
        node: Any?, inheritedDuration: Long, inheritedAuth: String?, full: Long,
        result: MutableList<QishuiStream>, depth: Int,
    ) {
        if (depth >= 12 || result.size >= 80) return
        if (node is JSONArray) {
            for (index in 0 until node.length()) collectStreams(node.opt(index), inheritedDuration, inheritedAuth, full, result, depth + 1)
            return
        }
        if (node !is JSONObject) return
        val meta = node.optJSONObject("video_meta")
        val expiry = node.optLong("expire_at")
        if (expiry > 0 && expiry <= System.currentTimeMillis() / 1000) return
        val time = number(node, "video_duration", "duration", "Duration") ?: meta?.optDouble("duration")?.takeIf { it.isFinite() }
        val duration = if (time != null && time > 0) (if (time > 1000) time else time * 1000).toLong() else inheritedDuration
        val ownAuth = authKeys.firstNotNullOfOrNull { node.text(it) } ?: listOf("encrypt_info", "EncryptInfo", "encryptInfo")
            .firstNotNullOfOrNull { name -> node.optJSONObject(name)?.let { item -> authKeys.firstNotNullOfOrNull { item.text(it) } } }
            ?: inheritedAuth
        if (duration > 0 && duration >= full - 1000) {
            val rate = (number(node, "bitrate", "Bitrate", "BitRate") ?: meta?.optDouble("bitrate") ?: 0.0).toLong()
            val size = number(node, "size", "Size", "FileSize")?.toLong()?.takeIf { it > 0 }
            val format = node.string("format", "Format", "codec", "Codec")?.lowercase()
            val name = node.string("quality", "Quality", "definition", "Definition")?.lowercase().orEmpty()
            val quality = when {
                format in setOf("flac", "alac", "wav") -> if (node.optInt("sample_rate") > 48_000 || node.optInt("bit_depth") > 16)
                    AudioQuality.HiRes else AudioQuality.Lossless
                "highest" in name -> AudioQuality.Extra
                "higher" in name -> AudioQuality.Higher
                else -> (bitrateBps(rate) ?: estimatedBitrate(size, duration))?.let(AudioHeader::lossyTier)
            }
            val url = addresses.firstNotNullOfOrNull { key -> mediaURI(node.text(key)) }
            if (url != null) result += QishuiStream(url, rate, ownAuth, quality, size)
        }
        node.keys().forEach { collectStreams(node.opt(it), duration, ownAuth, full, result, depth + 1) }
    }

    private fun trackInfo(id: String, fromPC: Boolean, session: Map<String, String> = credentials): JSONObject {
        require(id.matches(Regex("[0-9]{1,20}")))
        val query = mapOf("track_id" to id, "device_platform" to "web")
        return if (fromPC) get("$pc/luna/pc/track_v2", query + mapOf("media_type" to "track", "aid" to "386088",
            "channel" to "pc_web"), agent = browser, account = session)
        else get("$app/luna/h5/seo_track", query, agent = browser, account = session)
    }

    private fun track(body: JSONObject) = body.optJSONObject("track") ?: body.optJSONObject("track_info")
        ?: body.optJSONObject("seo_track")?.optJSONObject("track")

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

    private fun image(value: Any?, size: Int = 960): String? {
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

    internal fun validToken(value: String?) = value != null && value.length in 1..4096 &&
        value.all { it.code in 33..126 && it !in ";," }

    private fun mediaURI(value: String?): URI? = value?.let { runCatching { URI(it) }.getOrNull() }?.takeIf {
        val host = it.host?.lowercase(Locale.ROOT).orEmpty()
        it.scheme == "https" && it.userInfo == null && mediaDomains.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    private fun get(
        address: String, query: Map<String, String>, agent: String = "LunaPC/3.0.0(290101097)",
        account: Map<String, String> = emptyMap(), payload: JSONObject? = null,
    ): JSONObject {
        val encoded = query.entries.sortedBy { it.key }.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        return http(URI("$address?$encoded"), agent, payload, account["sessionid"])
    }

    private fun http(uri: URI, agent: String, payload: JSONObject? = null, session: String? = null): JSONObject {
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", agent)
            connection.setRequestProperty("Accept", "application/json")
            if (validToken(session) && uri.host in listOf("api.qishui.com", "beta-luna.douyin.com")) {
                connection.setRequestProperty("Cookie", "sessionid=$session")
            }
            if (payload != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(payload.toString().toByteArray()) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("汽水音乐请求失败（HTTP $status）")
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val statusInfo = body.optJSONObject("status_info")
            val code = statusInfo?.optInt("status_code") ?: body.optInt("status_code")
            if (code != 0) throw IOException("汽水音乐请求失败（$code）")
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun number(objectValue: JSONObject, vararg keys: String) =
        keys.firstNotNullOfOrNull { objectValue.optDouble(it).takeIf { value -> value.isFinite() } }

    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)
    private fun JSONObject.flag(key: String) = optString(key) in listOf("true", "1")
    private fun JSONObject.rows(key: String): List<JSONObject> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull(array::optJSONObject)
    }

    private val authKeys = listOf("play_auth", "PlayAuth", "spade_a", "SpadeA", "spadeA")
    private val addresses = listOf("main_url", "main_play_url", "MainPlayUrl", "MainUrl", "url", "backup_url",
        "backup_play_url", "BackupPlayUrl", "BackupUrl", "backup_url_1")
}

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
    return mapOf("userid" to uid, "sessionid" to session)
}

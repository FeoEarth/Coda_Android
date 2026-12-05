// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda's BodianMusicAPI.swift and BodianCatalog.swift.
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.absoluteValue
import kotlin.math.roundToLong

internal object Bodian {
    private const val origin = "https://bd-api.kuwo.cn"
    private const val lyricOrigin = "https://mlyric.kuwo.cn"
    private val numericID = Regex("[1-9][0-9]{0,19}")
    private val safeToken = Regex("[!-~]{1,4096}")
    private val beat = Regex("""<(-?\d{1,10}),(-?\d{1,10})>([^<]*)""")
    private val timestamp = Regex("""^\[(\d{1,4}):(\d{1,2}(?:\.\d{1,3})?)]""")
    private val factorTag = Regex("""\[kuwo:([0-7]+)]""")

    @Volatile var deviceID: String = UUID.randomUUID().toString().replace("-", "")
    @Volatile var credentials: Map<String, String> = emptyMap()

    private class Business(val code: Int) : IOException(when (code) {
        407 -> "波点音乐的这项内容限中国大陆使用"
        11012 -> "请重新登录波点音乐"
        20018 -> "波点音乐未授予歌曲播放权限"
        else -> "波点音乐请求失败（$code）"
    })

    fun searchKeywords(query: String): List<String> {
        val body = if (query.isBlank()) data("search/topic/word/list", account = emptyMap())
        else data("search/tip/v2/list", mapOf("keyword" to query), account = emptyMap())
        return SearchKeywords.bodian(body, query.isBlank())
    }

    fun search(keyword: String, kind: CatalogKind, page: Int = 0): CatalogResults {
        val type = when (kind) {
            CatalogKind.Songs -> "music"
            CatalogKind.Albums -> "album"
            CatalogKind.Artists -> "artist"
            CatalogKind.Playlists -> "playlist"
        }
        val limit = 20
        val body = data("search/$type/list", mapOf("keyword" to keyword, "correct" to "1",
            "pn" to page.toString(), "rn" to limit.toString()), account = emptyMap())
        val rows = body.rows("resultList")
        val total = body.optInt("total", -1)
        val next = bodianSearchNext(kind, page, limit, rows.size, total)
        return if (kind == CatalogKind.Songs) CatalogResults(tracks = rows.mapNotNull(::song).distinctBy(Track::id), nextOffset = next)
        else CatalogResults(entries = rows.mapNotNull { entry(it, kind) }.distinctBy(CatalogEntry::id), nextOffset = next)
    }

    fun charts(): List<CatalogEntry> =
        call("/api/service/home/bangNew").rows("data").flatMap { it.rows("bangList") }
            .mapNotNull { entry(it, CatalogKind.Playlists, source = 0)?.copy(isChart = true) }.distinctBy(CatalogEntry::id)

    fun collection(entry: CatalogEntry): List<Track> {
        val id = entry.id
        val query = mapOf("source" to entry.providerSource.toString())
        val rows = when (entry.kind) {
            CatalogKind.Albums -> pages("service/album/music/$id", "resultList", first = 0)
            CatalogKind.Artists -> data("service/artist/music/$id", mapOf("pn" to "0", "rn" to "100")).rows("resultList")
            CatalogKind.Playlists -> if (entry.providerSource == 0) pages("service/bang/$id/musics", "musics", first = 1)
            else pages("service/playlist/$id/musicList", "list", first = 1, extra = query)
            CatalogKind.Songs -> emptyList()
        }
        return rows.mapNotNull(::song).distinctBy(Track::id)
    }

    fun artistAlbumPage(id: Long, page: Int): CatalogPage {
        val body = data("service/artist/album/$id", mapOf("pn" to page.toString(),
            "rn" to ARTIST_ALBUM_PAGE_SIZE.toString()), account = emptyMap())
        val total = body.optInt("total", -1)
        val rows = body.rows("resultList")
        val more = if (total >= 0) page * ARTIST_ALBUM_PAGE_SIZE < total else rows.size == ARTIST_ALBUM_PAGE_SIZE
        val next = (page + 1).toString().takeIf { rows.isNotEmpty() && more }
        return CatalogPage(rows.mapNotNull { entry(it, CatalogKind.Albums) }.distinctBy(CatalogEntry::id), next)
    }

    fun qrKey(): String = call("/api/ucenter/login/qrCode", signed = true, account = emptyMap())
        .optJSONObject("data")?.text("qrCode") ?: throw IOException("无法生成波点登录二维码")

    fun qrUrl(key: String) = "https://bodian-oia.kuwo.cn/bodian/download.html?" +
        form(mapOf("pageName" to "login_pc", "pt" to "3", "id" to key))

    fun poll(key: String): LoginPoll {
        val status = call("/api/ucenter/login/qrCodeStatus", mapOf("qrCode" to key), signed = true, account = emptyMap())
            .optJSONObject("data")?.optInt("status")
        when (status) {
            1 -> return LoginPoll(801, emptyMap())
            2 -> return LoginPoll(800, emptyMap())
            3 -> Unit
            else -> throw IOException("无法识别波点扫码状态")
        }
        val login = try {
            val body = JSONObject().put("authType", 10).put("qrCode", key).toString()
            call("/api/ucenter/users/login", body = body, signed = true, account = emptyMap()).optJSONObject("data")
        } catch (error: Business) {
            if (error.code == 11027) return LoginPoll(802, emptyMap()) else throw error
        } ?: throw IOException("波点音乐未返回有效账号")
        val user = login.optJSONObject("userInfo") ?: login.optJSONObject("user") ?: JSONObject()
        val ids = listOf(login.text("id"), login.text("uid"), user.text("id"), user.text("uid")).filterNotNull()
        val id = ids.firstOrNull()?.takeIf { numericID.matches(it) && ids.all { candidate -> candidate == it } }
            ?: throw IOException("波点账号校验失败")
        val token = login.text("token")?.takeIf(safeToken::matches)
            ?: throw IOException("波点登录凭证无效")
        return LoginPoll(803, buildMap {
            put("userid", id)
            put("token", token)
            put("nickname", user.optString("nickname"))
            image(user.text("headImg") ?: user.text("avatarUrl"))?.let { put("avatar", it) }
        })
    }

    fun accountValidity(account: Map<String, String>): AccountValidity {
        val id = account["userid"]?.takeIf(String::isNotBlank) ?: return AccountValidity.Expired
        if (account["token"].isNullOrBlank()) return AccountValidity.Expired
        return try {
            call("/api/service/playlist/fond", mapOf("userId" to id, "fromUid" to id), signed = true, account = account)
            AccountValidity.Valid
        } catch (error: Business) {
            if (error.code == 11012) AccountValidity.Expired else AccountValidity.Unknown
        }
    }

    fun playlists(account: Map<String, String> = credentials): List<CatalogEntry> {
        val uid = account["userid"] ?: return emptyList()
        val query = mapOf("userId" to uid, "fromUid" to uid)
        val liked = data("service/playlist/fond", query, account)
        val own = data("service/playlist/userCreate", query, account).rows("playLists")
        val collected = pages("service/collect/4/list", "playLists", first = 1, extra = query, account = account)
            .filter { it.optInt("sourceType") != 6 }
        return (listOfNotNull(entry(liked, CatalogKind.Playlists, source = 5)?.copy(owned = true, likedList = true)) +
            own.mapNotNull { entry(it, CatalogKind.Playlists, source = 5)?.copy(owned = true) } +
            collected.mapNotNull { entry(it, CatalogKind.Playlists) }).distinctBy(CatalogEntry::id)
    }

    fun recentPlays(account: Map<String, String>): List<ListeningEntry> {
        if (account["userid"].isNullOrBlank() || account["token"].isNullOrBlank()) throw IOException("请登录波点音乐")
        val tracks = linkedMapOf<String, Track>()
        for (page in 1..20) {
            val response = data("playlist/history/page",
                mapOf("sourceType" to "1", "pn" to page.toString(), "rn" to "200"), account, signed = true)
            val rows = response.rows("list")
            val previousSize = tracks.size
            rows.mapNotNull(::song).forEach { tracks.putIfAbsent(it.id, it) }
            if (tracks.size >= 100 || tracks.size == previousSize || rows.size < 200 ||
                page * 200 >= response.optInt("total")) break
        }
        return tracks.values.take(100).map { ListeningEntry(it) }
    }

    fun stream(id: String, freeSign: String?): URI = stream(id, freeSign, AudioQuality.Standard)

    fun stream(id: String, freeSign: String?, quality: AudioQuality): URI = audioResource(id, freeSign, quality).url

    private val streamTiers = listOf(
        AudioQuality.Lossless to ("flac" to "2000kflac"),
        AudioQuality.Extra to ("mp3" to "320kmp3"),
        AudioQuality.Standard to ("mp3" to "128kmp3"),
    )

    fun audioResource(
        id: String, freeSign: String?, quality: AudioQuality, duration: Long = 0,
        highest: Boolean = false, rejected: RejectedAudio = RejectedAudio(),
    ): OfficialAudio {
        val order = AudioQualityPolicy.order(MusicProvider.Bodian, quality, highest)
        val reader = PlaybackReader(id, freeSign, duration)
        val candidates = AudioCandidates(order, rejected)
        for ((tier, encoding) in streamTiers) {
            if (tier !in order || "bodian/${encoding.second}" in rejected.variants) continue
            candidates.offer(candidates.tryResource { reader.read(encoding) }, fallback = tier == AudioQuality.Standard)
            if (candidates.canStop(tier)) break
        }
        reader.checkAccount()
        return candidates.result()
    }

    fun qualityOptions(id: String, freeSign: String?, duration: Long): List<DetectedQuality> {
        val reader = PlaybackReader(id, freeSign, duration)
        val candidates = AudioCandidates(AudioQualityPolicy.basic, RejectedAudio())
        val media = streamTiers.mapNotNull { (_, encoding) -> candidates.tryResource { reader.read(encoding) } }
        reader.checkAccount()
        return media.qualityOptions()
    }

    private class PlaybackReader(id: String, freeSign: String?, val duration: Long) {
        private val account = credentials
        private val allowed = mapOf("musicId" to id, "freeSign" to freeSign.orEmpty().take(4096))

        init {
            if (!numericID.matches(id)) throw TrackUnavailable()
            val right = data("play/music/v2/checkRight", allowed, account, signed = true).optInt("status", -1)
            if (right in setOf(-1, 3, 7)) throw TrackUnavailable()
        }

        fun checkAccount() {
            checkAudioRequest()
            if (credentials != account) throw IOException("波点音乐账号已切换")
        }

        fun read(encoding: Pair<String, String>): OfficialAudio? {
            checkAccount()
            val (format, rate) = encoding
            val audio = data("play/music/v2/audioUrl", allowed + mapOf(
                "devId" to deviceID, "format" to format, "br" to rate,
            ), account, signed = true)
            val url = safeHttps(audio.text("audioHttpsUrl") ?: audio.text("audioUrl") ?: return null) ?: return null
            val bitrate = bitrateBps(audio.text("bitrate")?.toLongOrNull())
            return OfficialAudioProbe.remote(url, "https://bodian-oia.kuwo.cn/", duration, bitrate)
                ?.copy(tierCode = "bodian/$rate")
        }
    }

    fun comments(id: String, hot: Boolean, cursor: String?): CommentsPage {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val path = if (hot) "/api/comments/v3/hot" else "/api/comments/v3/new"
        val body = call(path, mapOf("moduleType" to "2", "moduleId" to id,
            "pn" to page.toString(), "rn" to "30"), platform = "android").optJSONObject("data")
            ?: throw IOException("波点评论暂时无法读取")
        val items = body.optJSONArray("comment_list").objects()
        fun author(item: JSONObject): SongComment.Author? {
            val user = item.optJSONObject("userInfo") ?: item.optJSONObject("user") ?: item
            return commentAuthor(user.string("userId", "uid"), item.string("nickname") ?: user.string("nickname"),
                item.string("headImg") ?: user.string("headImg", "avatarUrl"))
        }
        val rows = items.mapNotNull { item ->
            commentRow(item.string("id"), author(item), item.string("content"), item.commentCount("likeCount") ?: 0,
                item.commentFlag("liked", "isLiked") == true, commentTime(item.string("createTime")),
                item.commentReplies("beReplied", "replyList") { author(it) }, fallbackName = "波点音乐用户")
        }
        return CommentsPage(rows, (page + 1).toString().takeIf { items.isNotEmpty() && body.commentFlag("more") == true },
            body.commentCount("comment_total"))
    }

    fun lyrics(id: String): TrackLyrics {
        require(numericID.matches(id))
        val query = "type=lyric&req=2&lrcx=1&rid=$id&songname=&artist=&corp=kuwo&fromchannel=bodian"
        val encoded = Base64.getEncoder().encodeToString(query.toByteArray())
        val content = call("/mobi.s", mapOf("f" to "bodian", "q" to encoded),
            lyric = true, account = emptyMap()).optJSONObject("data")?.text("content") ?: ""
        return decodeLyrics(String(Base64.getDecoder().decode(content), Charsets.UTF_8))
    }

    internal fun decodeLyrics(content: String): TrackLyrics {
        val factors = factorTag.find(content)?.groupValues?.get(1)?.toIntOrNull(8) ?: 11
        val startFactor = factors / 10
        val durationFactor = factors % 10
        val originals = mutableListOf<String>()
        val primaryStamps = mutableSetOf<Long>()
        val translations = linkedMapOf<Long, String>()
        val timed = mutableListOf<String>()
        val wordTiming = startFactor > 0 && durationFactor > 0
        for (raw in content.lineSequence()) {
            val line = raw.trim()
            val head = timestamp.find(line) ?: continue
            val start = head.groupValues[1].toLong() * 60_000 + (head.groupValues[2].toDouble() * 1000).roundToLong()
            val remainder = line.substring(head.range.last + 1)
            val words = beat.findAll(remainder).toList()
            val prefix = words.firstOrNull()?.range?.first?.let { remainder.substring(0, it) }.orEmpty()
            val text = if (words.isEmpty()) remainder else prefix + words.joinToString("") { it.groupValues[3] }
            if (text.isBlank()) continue
            val lrc = head.value + text
            // A duplicate LRCX row with only zero/untimed markers is
            // commonly the translation. Keep independently timed voices.
            val voiced = wordTiming && words.any { mark ->
                val a = mark.groupValues[1].toLong()
                val b = mark.groupValues[2].toLong()
                ((a - b) / (2L * durationFactor)).absoluteValue > 0
            }
            if (!primaryStamps.add(start) && !voiced) {
                translations.putIfAbsent(start, lrc)
                continue
            }
            originals += lrc
            if (!wordTiming || words.isEmpty() || prefix.isNotBlank()) continue
            var end = start
            val syllables = words.joinToString("") { word ->
                val a = word.groupValues[1].toLong()
                val b = word.groupValues[2].toLong()
                val absoluteStart = start + ((a + b) / (2L * startFactor)).absoluteValue
                val duration = ((a - b) / (2L * durationFactor)).absoluteValue
                end = maxOf(end, absoluteStart + duration)
                "($absoluteStart,$duration,0)${word.groupValues[3]}"
            }
            timed.add("[$start,${end - start}]$syllables")
        }
        return TrackLyrics(originals.joinToString("\n"), translations.values.joinToString("\n"),
            timed.joinToString("\n"), "")
    }

    private fun pages(
        path: String, field: String, first: Int, extra: Map<String, String> = emptyMap(),
        account: Map<String, String> = credentials,
    ): List<JSONObject> {
        val items = mutableListOf<JSONObject>()
        for (page in first until first + 20) {
            val response = data(path, extra + mapOf("pn" to page.toString(), "rn" to "100"), account)
            val rows = response.rows("resultList").ifEmpty { response.rows(field) }
            items += rows
            val fetched = (page - first + 1) * 100
            val total = response.optInt("total", -1)
            if (rows.isEmpty() || (if (total >= 0) fetched >= total else rows.size < 100)) break
        }
        return items
    }

    private fun song(item: JSONObject): Track? {
        val id = item.text("id")?.takeIf(numericID::matches) ?: return null
        val title = item.text("songName") ?: item.text("name") ?: return null
        val artists = item.rows("artists").mapNotNull { row ->
            row.text("name")?.let { TrackArtist(it, (row.text("id") ?: row.text("artistId"))?.toLongOrNull() ?: 0L) }
        }
        val artistNames = artists.joinToString(" / ", transform = TrackArtist::name).ifBlank { item.optString("artist") }
        return Track("bodian:$id", title, artistNames, item.optString("album"),
            image(item.text("albumPic")), item.optLong("duration").coerceAtLeast(0L) * 1000,
            providerToken = (item.text("freeSign") ?: item.text("fsig"))?.take(4096),
            albumId = item.text("albumId")?.toLongOrNull(), artists = artists, isrc = item.text("isrc"))
    }

    private fun entry(item: JSONObject, kind: CatalogKind, source: Int? = null): CatalogEntry? {
        val id = (if (kind == CatalogKind.Albums) item.text("albumId")
            else if (kind == CatalogKind.Artists) item.text("artistId") else null)
            ?: item.text("id") ?: return null
        val number = id.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val name = item.text("name") ?: return null
        return CatalogEntry(number, name, item.optString("artist"), image(item.text("pic")), kind,
            MusicProvider.Bodian, source ?: item.optInt("sourceType", item.optInt("source", 4)),
            trackCount = item.optInt("musicCount"))
    }

    private fun image(url: String?): String? =
        url?.let { value ->
            val candidate = if (value.matches(Regex("http://[\\w-]+\\.kuwo\\.cn/.*")))
                value.replaceFirst("http://", "https://") else value
            safeHttps(candidate)?.toASCIIString()
        }

    private fun safeHttps(value: String): URI? = runCatching { URI(value) }.getOrNull()
        ?.takeIf { it.scheme.equals("https", true) && it.host != null && it.userInfo == null }

    private fun data(
        path: String, query: Map<String, String> = emptyMap(), account: Map<String, String> = credentials,
        signed: Boolean = false,
    ): JSONObject = call("/api/$path", query, signed = signed, account = account).optJSONObject("data") ?: JSONObject()

    private fun call(
        path: String, query: Map<String, String> = emptyMap(), body: String = "",
        signed: Boolean = false, lyric: Boolean = false, account: Map<String, String> = credentials,
        platform: String = "win",
    ): JSONObject {
        val parameters = query + mapOf("uid" to account["userid"].orEmpty().ifEmpty { "-1" }, "token" to account["token"].orEmpty())
        val encoded = if (signed) {
            val unsigned = form(parameters + ("timestamp" to System.currentTimeMillis().toString()))
            "$unsigned&sign=${sign(path, unsigned, body)}"
        } else form(parameters)

        val connection = URI((if (lyric) lyricOrigin else origin) + "$path?$encoded").toURL()
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            val id = deviceID
            val headers = mapOf(
                "User-Agent" to "Dart/3.3 (dart:io)", "plat" to platform, "channel" to "W1",
                "ver" to "1.1.7", "svrver" to "13", "api-ver" to "application/json", "brand" to "Windows",
                "net" to "wifi", "devid" to id, "qimei36" to id, "Content-Type" to "application/json",
            )
            headers.forEach(connection::setRequestProperty)
            account["userid"]?.let { connection.setRequestProperty("uid", it) }
            account["token"]?.let { connection.setRequestProperty("token", it) }
            if (body.isNotEmpty()) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("波点音乐请求失败（HTTP $status）")
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val code = response.optInt("code", -1)
            if (code != 200) throw Business(code)
            return response
        } finally {
            connection.disconnect()
        }
    }

    internal fun sign(path: String, query: String, body: String = ""): String {
        val letters = query.filter { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }
            .toCharArray().sortedArray().concatToString()
        val digest = if (body.isEmpty()) "" else md5(body + "kuwotest")
        return md5("kuwotest$letters$digest$path")
    }

    private fun md5(text: String): String = MessageDigest.getInstance("MD5").digest(text.toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun form(query: Map<String, String>) = query.entries.joinToString("&") {
        "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

    private fun JSONObject.rows(key: String): List<JSONObject> {
        val array = optJSONArray(key) ?: JSONArray()
        return (0 until array.length()).mapNotNull(array::optJSONObject)
    }
}

// The songs endpoint advertises a one-page total even when the next page has new tracks.
internal fun bodianSearchNext(kind: CatalogKind, page: Int, limit: Int, count: Int, total: Int): Int? {
    val next = page + 1
    return next.takeIf {
        count > 0 && (total > next * limit || (kind == CatalogKind.Songs || total < 0) && count >= limit)
    }
}

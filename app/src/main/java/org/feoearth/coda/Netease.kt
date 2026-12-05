// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from Coda's NeteaseCrypto.swift, NeteaseClient.swift, NeteaseAPI.swift and Track.swift.
package org.feoearth.coda

import android.content.Context

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.IvParameterSpec
import java.util.Base64

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val artwork: String? = null,
    val duration: Long = 0,
    val localUri: String? = null,
    val mediaMid: String? = null,
    val providerToken: String? = null,
    val providerSongID: String? = null,
    val albumId: Long? = null,
    val fee: Int = 0,
    val qualityHashes: Map<String, String> = emptyMap(),
    val artists: List<TrackArtist> = emptyList(),
    val albumMid: String? = null,
    val aliases: List<String> = emptyList(),
    val isrc: String? = null,
    val localFilename: String? = null,
    val privateCloud: Boolean = false,
    val cloudAccount: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("artist", artist)
        .put("album", album).put("artwork", artwork).put("duration", duration).put("localUri", localUri).put("mediaMid", mediaMid).put("providerToken", providerToken).put("providerSongID", providerSongID)
        .put("albumId", albumId).put("fee", fee).put("albumMid", albumMid).apply {
            if (privateCloud) put("privateCloud", true).put("cloudAccount", cloudAccount)
            if (aliases.isNotEmpty()) put("aliases", JSONArray(aliases))
            put("isrc", isrc).put("localFilename", localFilename)
            if (qualityHashes.isNotEmpty()) put("qualityHashes", JSONObject(qualityHashes))
            if (artists.isNotEmpty()) put("artistLinks", JSONArray(artists.map {
                JSONObject().put("name", it.name).put("id", it.id).put("mid", it.mid).put("aliases", JSONArray(it.aliases))
            }))
        }

    companion object {
        fun fromJson(json: JSONObject) = Track(
            json.getString("id"), json.getString("title"), json.optString("artist"),
            json.optString("album"), json.stringOrNull("artwork"), json.optLong("duration"),
            json.stringOrNull("localUri"), json.stringOrNull("mediaMid"), json.stringOrNull("providerToken"),
            json.stringOrNull("providerSongID"),
            json.optLong("albumId").takeIf { it > 0 }, json.optInt("fee"),
            json.optJSONObject("qualityHashes")?.let { hashes ->
                hashes.keys().asSequence().mapNotNull { key -> hashes.stringOrNull(key)?.let { key to it } }.toMap()
            }.orEmpty(),
            json.optJSONArray("artistLinks").objects().mapNotNull { item ->
                item.stringOrNull("name")?.let { TrackArtist(it, item.optLong("id"), item.stringOrNull("mid"), item.optJSONArray("aliases").lyricNames()) }
            },
            json.stringOrNull("albumMid"), json.optJSONArray("aliases").lyricNames(),
            json.stringOrNull("isrc"), json.stringOrNull("localFilename"), json.optBoolean("privateCloud"),
            json.stringOrNull("cloudAccount"),
        )

        fun fromNetease(song: JSONObject): Track {
            val artists = song.optJSONArray("ar") ?: song.optJSONArray("artists")
            val album = song.optJSONObject("al") ?: song.optJSONObject("album")
            val artwork = album?.stringOrNull("picUrl")?.replaceFirst("http://", "https://")
            return Track(
                song.getLong("id").toString(),
                song.optString("name"),
                (0 until (artists?.length() ?: 0)).mapNotNull {
                    artists?.optJSONObject(it)?.stringOrNull("name")
                }.joinToString(" / "),
                album?.optString("name").orEmpty(),
                artwork,
                song.optLong("dt", song.optLong("duration")),
                albumId = album?.optLong("id")?.takeIf { it > 0 },
                fee = song.optInt("fee"),
                artists = artists.objects().mapNotNull { item ->
                    item.stringOrNull("name")?.let { TrackArtist(it, item.optLong("id"), aliases = item.lyricAliases()) }
                },
                aliases = song.lyricAliases(),
                isrc = song.stringOrNull("isrc") ?: song.stringOrNull("ISRC"),
            )
        }
    }
}

data class TrackArtist(val name: String, val id: Long = 0, val mid: String? = null, val aliases: List<String> = emptyList())

internal fun JSONArray?.lyricNames(): List<String> =
    if (this == null) emptyList() else (0 until minOf(length(), 30)).mapNotNull { optString(it).takeIf(String::isNotBlank) }

internal fun JSONObject.lyricAliases() = (listOf("alia", "alias", "transNames", "tns").flatMap {
    optJSONArray(it).lyricNames()
} + listOfNotNull(stringOrNull("transName"), stringOrNull("trans"))).distinct()

internal val Track.libraryProvider: MusicProvider?
    get() = when {
        localUri != null -> null
        id.startsWith("qq:") -> MusicProvider.QQ
        id.startsWith("qishui:") -> MusicProvider.Qishui
        id.toLongOrNull() != null -> MusicProvider.Netease
        else -> null
    }

private fun JSONObject.stringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

internal object NeteaseCrypto {
    fun eapi(apiPath: String, json: String): String {
        val message = "nobody${apiPath}use${json}md5forencrypt"
        val digest = MessageDigest.getInstance("MD5").digest(message.toByteArray()).hex(false)
        val body = "$apiPath-36cd479b6b5-$json-36cd479b6b5-$digest"
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec("e82ckenh8dichen8".toByteArray(), "AES"))
        return cipher.doFinal(body.toByteArray()).hex(true)
    }

    fun weapi(json: String): Map<String, String> {
        fun encrypt(bytes: ByteArray, key: String) = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), IvParameterSpec("0102030405060708".toByteArray()))
        }.doFinal(bytes)
        val first = Base64.getEncoder().encode(encrypt(json.toByteArray(), "0CoJUm6Qyw8W8jud"))
        val second = Base64.getEncoder().encodeToString(encrypt(first, "kumone2026abcDEF"))
        val rsa = "38cef2efdbcc1cfd6a44d81620dae5d23091f50ef27e01a1b1bb7e998e0fde2d" +
            "7ab6002a9e79a3c195f661cbde80e21e6245997b11b54d28407115822f95d447" +
            "7cc06b5a77de46fab6568410abf1229abef81b4c8588f386149010d190bb0b04" +
            "f064be330bd877a4d4b99514febbdb4335b10744b13d9f7ee24d314d6e62cdc9"
        return mapOf("params" to second, "encSecKey" to rsa)
    }

    private fun ByteArray.hex(uppercase: Boolean): String {
        val alphabet = if (uppercase) "0123456789ABCDEF" else "0123456789abcdef"
        return buildString(size * 2) {
            for (byte in this@hex) {
                val value = byte.toInt() and 255
                append(alphabet[value shr 4])
                append(alphabet[value and 15])
            }
        }
    }
}

internal class NeteaseServiceError(val code: Int) : IOException("网易云音乐请求失败（$code）")

internal class TrackUnavailable(message: String = "当前平台未提供这首歌的完整音频") : IOException(message)

internal data class TrackLyrics(
    val original: String,
    val translation: String,
    val timed: String,
    val romanization: String,
    val instrumental: Boolean = false,
    val additionalTiming: List<String> = emptyList(),
    val timedTranslation: String = "",
    val timedRomanization: String = "",
)

enum class MusicProvider(val label: String, val hasCollections: Boolean, val hasCharts: Boolean) {
    Netease("网易云音乐", true, true),
    QQ("QQ 音乐", true, true),
    Kugou("酷狗音乐", true, true),
    Qishui("汽水音乐", false, true),
    Bodian("波点音乐", true, true),
}

enum class CatalogKind(val label: String, val searchCode: Int, val responseKey: String) {
    Songs("歌曲", 1, "songs"),
    Artists("歌手", 100, "artists"),
    Albums("专辑", 10, "albums"),
    Playlists("歌单", 1000, "playlists"),
}

data class CatalogEntry(
    val id: Long,
    val title: String,
    val subtitle: String,
    val artwork: String?,
    val kind: CatalogKind,
    val provider: MusicProvider = MusicProvider.Netease,
    val providerSource: Int = 0,
    val remoteKey: String? = null,
    val owned: Boolean = false,
    val likedList: Boolean = false,
    val isChart: Boolean = false,
    val playCount: Long = 0,
    val trackCount: Int = 0,
    val releaseTime: Long = 0,
    val releaseType: String? = null,
    val isRadio: Boolean = false,
    val qishuiRadio: QishuiRadio? = null,
) : java.io.Serializable {
    fun displayTrack() = Track("collection:$id", title, subtitle, artwork = artwork)

    private companion object {
        const val serialVersionUID = -6952089461989381340L
    }
}

internal data class CatalogResults(
    val tracks: List<Track> = emptyList(), val entries: List<CatalogEntry> = emptyList(), val nextOffset: Int? = null,
) {
    fun append(page: CatalogResults): CatalogResults {
        val songs = (tracks + page.tracks).distinctBy(Track::id)
        val cards = (entries + page.entries).distinctBy { it.remoteKey ?: it.id.toString() }
        val next = page.nextOffset?.takeIf { it != nextOffset && (songs.size > tracks.size || cards.size > entries.size) }
        return CatalogResults(songs, cards, next)
    }
}
internal const val ARTIST_ALBUM_PAGE_SIZE = 20
internal data class CatalogPage(val entries: List<CatalogEntry>, val next: String? = null)
data class ChartRank(val position: Int, val previous: Int? = null, val growth: Double? = null)
internal data class CollectionDetails(
    val tracks: List<Track> = emptyList(),
    val title: String? = null,
    val subtitle: String? = null,
    val artwork: String? = null,
    val avatar: String? = null,
    val trackCount: Int? = null,
    val albumCount: Int? = null,
    val releaseTime: Long = 0,
    val playCount: Long = 0,
    val ranks: Map<String, ChartRank> = emptyMap(),
)

data class NeteaseAccount(val id: Long, val nickname: String, val avatar: String? = null)
internal data class LoginPoll(val code: Int, val cookies: Map<String, String>)

internal object Netease {
    @Volatile
    var session: Map<String, String> = emptyMap()

    @Volatile
    var activeAccountID: Long? = null

    @Volatile private var installationId: String? = null
    val deviceId: String get() = installationId ?: fallbackDeviceId
    private val fallbackDeviceId = java.util.UUID.randomUUID().toString().replace("-", "").uppercase()

    @Synchronized
    fun configure(context: Context) {
        if (installationId != null) return
        val preferences = context.applicationContext.getSharedPreferences("netease-installation", Context.MODE_PRIVATE)
        installationId = preferences.getString("deviceId", null) ?: fallbackDeviceId.also {
            preferences.edit().putString("deviceId", it).apply()
        }
    }

    fun qrKey(): String = request("/login/qrcode/unikey", JSONObject().put("type", 3), emptyMap())
        .stringOrNull("unikey") ?: throw IOException("无法生成登录二维码")

    fun qrUrl(key: String): String = "https://music.163.com/login?codekey=${URLEncoder.encode(key, "UTF-8")}"

    fun pollLogin(key: String): LoginPoll {
        var cookies = emptyMap<String, String>()
        val response = request("/login/qrcode/client/login", JSONObject().put("key", key).put("type", 3),
            emptyMap(), 800..803) { headers -> cookies = authCookies(headers) }
        return LoginPoll(response.getInt("code"), cookies)
    }

    fun sendSms(phone: String, countryCode: String) {
        postWebForm("/api/sms/captcha/sent", mapOf("ctcode" to countryCode, "cellphone" to phone,
            "secrete" to "music_middleuser_pclogin"), emptyMap(), WEB_AGENT)
    }

    fun loginCellphone(phone: String, countryCode: String, captcha: String): Map<String, String> {
        var cookies = emptyMap<String, String>()
        postWebForm("/api/w/login/cellphone", mapOf("type" to "1", "https" to "true", "phone" to phone,
            "countrycode" to countryCode, "captcha" to captcha, "remember" to "true"), emptyMap(), WEB_AGENT,
            onHeaders = { cookies = authCookies(it) })
        if ("MUSIC_U" !in cookies) throw IOException("网易云音乐未返回登录凭证")
        return cookies
    }

    fun renewSession(cookies: Map<String, String>): Map<String, String> {
        if ("MUSIC_U" !in cookies) return cookies
        var renewed = emptyMap<String, String>()
        request("/login/token/refresh", JSONObject(), cookies, onHeaders = { renewed = authCookies(it) })
        return cookies + renewed
    }

    fun account(cookies: Map<String, String> = session): NeteaseAccount? {
        if (cookies["MUSIC_U"].isNullOrBlank()) return null
        val user = request("/nuser/account/get", JSONObject(), cookies).optJSONObject("profile") ?: return null
        val id = user.optLong("userId").takeIf { it > 0 } ?: return null
        return NeteaseAccount(id, user.optString("nickname"), user.artworkUrl()?.takeIf { it.startsWith("https://") })
    }

    fun userPlaylists(id: Long, cookies: Map<String, String> = session): List<CatalogEntry> {
        val response = request("/user/playlist", JSONObject().put("uid", id).put("limit", 1000)
            .put("offset", 0).put("includeVideo", true), cookies)
        return entries(response.optJSONArray("playlist"), CatalogKind.Playlists, ownerID = id)
    }

    internal fun subscriptions(kind: CatalogKind, cookies: Map<String, String>): List<CatalogEntry> {
        val resource = subscriptionResource(kind)
        return fetchSubscriptionPages(kind) { offset, limit ->
            request("/$resource/sublist", JSONObject().put("limit", limit).put("offset", offset)
                .put("total", true), cookies)
        }
    }

    internal fun setSubscription(entry: CatalogEntry, saved: Boolean, cookies: Map<String, String>) {
        require(entry.id > 0 && entry.provider == MusicProvider.Netease && !cookies["MUSIC_U"].isNullOrBlank())
        val resource = subscriptionResource(entry.kind)
        val path = "/$resource/${if (saved) "sub" else "unsub"}"
        if (entry.kind == CatalogKind.Artists) {
            // The follow API takes a plain web form and rejects desktop EAPI.
            val form = mapOf("artistId" to entry.id.toString(), "artistIds" to "[${entry.id}]")
            postWebForm("/api$path", form, cookies + ("os" to "web"),
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15")
        } else {
            val code = request(path, JSONObject().put("id", entry.id), cookies).optInt("code", -1)
            if (code != 200) throw NeteaseServiceError(code)
        }
    }

    private fun subscriptionResource(kind: CatalogKind): String = when (kind) {
        CatalogKind.Albums -> "album"
        CatalogKind.Artists -> "artist"
        else -> error("Unsupported NetEase subscription kind: $kind")
    }

    internal fun fetchSubscriptionPages(
        kind: CatalogKind, fetch: (offset: Int, limit: Int) -> JSONObject,
    ): List<CatalogEntry> {
        val limit = 100
        val collected = linkedMapOf<Long, CatalogEntry>()
        var offset = 0
        while (true) {
            val response = fetch(offset, limit)
            val items = response.optJSONArray("data") ?: throw IOException("网易云收藏列表响应缺少数据")
            val previousSize = collected.size
            entries(items, kind).forEach { collected.putIfAbsent(it.id, it) }
            offset += items.length()
            val more = when {
                response.has("hasMore") && !response.isNull("hasMore") -> response.optBoolean("hasMore")
                response.has("count") -> offset < response.optInt("count")
                else -> items.length() >= limit
            }
            if (!more) return collected.values.toList()
            if (collected.size == previousSize) throw IOException("网易云收藏列表分页没有返回新条目")
        }
    }

    fun likedTrackIDs(uid: Long, cookies: Map<String, String>): Set<Long> {
        val items = request("/song/like/get", JSONObject().put("uid", uid), cookies).optJSONArray("ids")
            ?: return emptySet()
        return (0 until items.length()).map { items.optLong(it) }.filter { it > 0 }.toSet()
    }

    fun likeTrack(id: Long, liked: Boolean, cookies: Map<String, String>) {
        request("/radio/like", JSONObject().put("alg", "itembased").put("trackId", id.toString())
            .put("like", liked.toString()).put("time", "3"), cookies)
    }

    fun createPlaylist(name: String, isPrivate: Boolean, cookies: Map<String, String>) {
        request("/playlist/create", JSONObject().put("name", name).put("privacy", if (isPrivate) 10 else 0)
            .put("type", "NORMAL"), cookies)
    }

    fun deletePlaylist(id: Long, cookies: Map<String, String>) {
        request("/playlist/remove", JSONObject().put("ids", "[$id]"), cookies)
    }

    fun subscribePlaylist(id: Long, saved: Boolean, cookies: Map<String, String>) {
        require(id > 0)
        val response = request("/playlist/${if (saved) "subscribe" else "unsubscribe"}", JSONObject().put("id", id), cookies)
        val status = response.optInt("code", -1)
        if (status != 200) throw NeteaseServiceError(status)
    }

    fun playlistTrack(playlistID: Long, trackID: Long, add: Boolean, cookies: Map<String, String>) {
        val path = "/playlist/manipulate/tracks"
        val body = JSONObject().put("op", if (add) "add" else "del").put("pid", playlistID)
            .put("trackIds", "[$trackID]").put("imme", "true")
        try {
            request(path, body, cookies)
        } catch (error: NeteaseServiceError) {
            if (!add || error.code != 512) throw error
            request(path, body.put("trackIds", "[$trackID,$trackID]"), cookies)
        }
    }

    fun comments(id: Long, hot: Boolean, cursor: String?, cookies: Map<String, String> = session): CommentsPage {
        val (offset, beforeTime) = NeteaseCommentCursor.decode(cursor)
        val pageSize = 20
        val path = if (hot) "/v1/resource/hotcomments/R_SO_4_$id" else "/v1/resource/comments/R_SO_4_$id"
        val response = webRequest(path, JSONObject().put("rid", id).put("offset", offset).put("limit", pageSize)
            .put("beforeTime", beforeTime), cookies)
        val list = response.optJSONArray(if (hot) "hotComments" else "comments").objects()
        fun author(user: JSONObject?) = commentAuthor(user?.string("userId"), user?.string("nickname"), user?.string("avatarUrl"))
        val rows = list.mapNotNull { row ->
            val commentId = row.string("commentId")?.toLongOrNull()?.toString() ?: return@mapNotNull null
            val user = author(row.optJSONObject("user")) ?: SongComment.Author(nickname = "网易云用户")
            SongComment(commentId, user.copy(nickname = user.nickname.ifBlank { "网易云用户" }),
                row.opt("content") as? String ?: "", commentTime(row.string("time")), row.commentCount("likedCount") ?: 0,
                row.commentFlag("liked") == true, row.commentReplies("beReplied") { author(it.optJSONObject("user")) })
        }
        val more = (if (hot) response.commentFlag("hasMore", "more") else response.commentFlag("more", "hasMore"))
            ?: (list.size >= pageSize)
        val nextOffset = offset + list.size
        val nextBefore = if (nextOffset >= 5000) list.lastOrNull()?.optLong("time")?.takeIf { it > 0 } ?: beforeTime else 0L
        val next = if (list.isNotEmpty() && more) NeteaseCommentCursor(nextOffset, nextBefore).encode() else null
        return CommentsPage(rows, next, response.commentCount("total"))
    }

    fun changeCommentLike(track: Long, comment: Long, liked: Boolean, cookies: Map<String, String>) {
        webRequest("/v1/comment/${if (liked) "like" else "unlike"}",
            JSONObject().put("threadId", "R_SO_4_$track").put("commentId", comment), cookies)
    }

    fun sendComment(track: Long, content: String, replying: Long?, cookies: Map<String, String>) {
        val body = JSONObject().put("threadId", "R_SO_4_$track").put("content", content)
        replying?.let { body.put("commentId", it) }
        request("/resource/comments/${if (replying == null) "add" else "reply"}", body, cookies)
    }

    fun deleteComment(track: Long, comment: Long, cookies: Map<String, String>) {
        request("/resource/comments/delete", JSONObject().put("threadId", "R_SO_4_$track").put("commentId", comment), cookies)
    }

    internal fun webRequest(
        path: String, payload: JSONObject, cookies: Map<String, String> = session, allowEmpty: Boolean = false,
    ): JSONObject {
        val csrf = cookies["__csrf"].orEmpty()
        payload.put("csrf_token", csrf)
        val extra = if (csrf.isEmpty()) "" else "?csrf_token=${URLEncoder.encode(csrf, "UTF-8")}"
        return postWebForm("/weapi$path$extra", NeteaseCrypto.weapi(payload.toString()),
            mapOf("os" to "pc", "appver" to "3.1.17") + cookies, allowEmpty = allowEmpty)
    }

    private fun postWebForm(
        path: String, form: Map<String, String>, cookies: Map<String, String>,
        userAgent: String = "Mozilla/5.0", allowEmpty: Boolean = false,
        onHeaders: ((Map<String?, List<String>>) -> Unit)? = null,
    ): JSONObject {
        val connection = URI("https://music.163.com$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Referer", "https://music.163.com/")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            val body = form.entries.joinToString("&") {
                "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}"
            }
            connection.outputStream.use { it.write(body.toByteArray()) }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("网易云音乐请求失败（HTTP $status）")
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (allowEmpty && response.isBlank()) return JSONObject()
            val data = JSONObject(response)
            val code = data.optInt("code", -1)
            if (code != 200) throw NeteaseServiceError(code)
            onHeaders?.invoke(connection.headerFields)
            return data
        } finally {
            connection.disconnect()
        }
    }

    fun recommended(cookies: Map<String, String> = session): List<CatalogEntry> = entries(
        request("/personalized/playlist", JSONObject().put("limit", 30).put("total", true).put("n", 1000), cookies)
            .optJSONArray("result"), CatalogKind.Playlists,
    )

    fun explorePlaylists(category: String, cursor: Long): CatalogPage {
        val quality = category == "精品歌单"
        val size = 50
        val path = if (quality) "/playlist/highquality/list" else "/playlist/list"
        val payload = JSONObject().put("cat", if (quality) "全部" else category).put("limit", size).put("total", true)
        if (quality) payload.put("lasttime", cursor) else payload.put("order", "hot").put("offset", cursor)
        val body = request(path, payload, cookies = emptyMap())
        val rows = body.optJSONArray("playlists") ?: throw IOException("网易云歌单目录响应不完整")
        val next = if (quality) body.optLong("lasttime") else cursor + size
        val more = rows.length() > 0 && body.optBoolean("more") &&
            if (quality) next > 0 && next != cursor else next < 500
        return CatalogPage(entries(rows, CatalogKind.Playlists), next.toString().takeIf { more })
    }

    fun radarPlaylists(cookies: Map<String, String> = session): List<CatalogEntry> =
        radarEntries(request("/pc/customize/block/page", JSONObject().put("newStyle", true), cookies))

    internal fun radarEntries(response: JSONObject): List<CatalogEntry> =
        response.optJSONObject("data")?.optJSONArray("blocks").objects()
            .filter { it.optString("code") == "CUSTOMIZE_PLAYLIST_MGC" }
            .flatMap { it.optJSONArray("creatives").objects() }
            .mapNotNull { creative ->
                val entry = creative.optJSONArray("resources").objects().firstOrNull {
                    it.optString("resourceType") in listOf("playlist", "list") && it.optBoolean("valid", true) && it.optLong("resourceId") > 0
                } ?: return@mapNotNull null
                val ui = creative.optJSONObject("uiElement")
                val name = ui?.optJSONObject("mainTitle")?.stringOrNull("title") ?: "雷达歌单"
                val left = name.substringBeforeLast('|').trim()
                val right = name.substringAfterLast('|', "").trim()
                val useRight = right.contains("雷达") || right.endsWith("歌单")
                val cover = ui?.optJSONArray("images")?.optJSONObject(0)?.stringOrNull("imageUrl")?.replaceFirst("http://", "https://")
                CatalogEntry(entry.getLong("resourceId"), if (useRight) right else left, if (useRight) left else right,
                    cover, CatalogKind.Playlists)
            }.distinctBy { it.id }

    fun dailySongs(cookies: Map<String, String> = session, refresh: Boolean = false): List<Track> = tracks(
        request("/v3/discovery/recommend/songs", JSONObject().apply { if (refresh) put("afresh", true) }, cookies)
            .optJSONObject("data")?.optJSONArray("dailySongs"),
    )

    fun personalRadio(cookies: Map<String, String> = session): List<Track> =
        tracks(request("/v1/radio/get", JSONObject(), cookies).optJSONArray("data"))

    private fun authCookies(headers: Map<String?, List<String>>): Map<String, String> =
        headers.entries.filter { it.key.equals("Set-Cookie", ignoreCase = true) }
            .flatMap { it.value }.mapNotNull { raw ->
                val parts = raw.substringBefore(';').split('=', limit = 2)
                if (parts.size == 2 && parts[0] in listOf("MUSIC_U", "__csrf") &&
                    parts[1].isNotBlank() && parts[1].all { it.code in 33..126 && it !in ",;" }
                ) parts[0] to parts[1] else null
            }.toMap()

    fun searchKeywords(query: String): List<String> {
        val path = if (query.isBlank()) "/search/defaultkeyword/get" else "/search/suggest/web"
        val payload = if (query.isBlank()) JSONObject() else JSONObject().put("s", query)
        return SearchKeywords.netease(request(path, payload, cookies = emptyMap()), query.isBlank())
    }

    fun search(keyword: String, kind: CatalogKind, offset: Int = 0, limit: Int = 50, anonymous: Boolean = false): CatalogResults {
        val response = request("/cloudsearch/pc", JSONObject().put("s", keyword)
            .put("type", kind.searchCode).put("limit", limit).put("offset", offset).put("total", true),
            cookies = if (anonymous) emptyMap() else session)
        val result = response.optJSONObject("result")
        val items = result?.optJSONArray(kind.responseKey)
        val count = items?.length() ?: 0
        val totalKey = when (kind) {
            CatalogKind.Songs -> "songCount"
            CatalogKind.Artists -> "artistCount"
            CatalogKind.Albums -> "albumCount"
            CatalogKind.Playlists -> "playlistCount"
        }
        val total = result?.optInt(totalKey, -1) ?: -1
        val next = (offset + count).takeIf { count == limit && (total < 0 || it < total) }
        return if (kind == CatalogKind.Songs) CatalogResults(tracks = tracks(items), nextOffset = next)
        else CatalogResults(entries = entries(items, kind), nextOffset = next)
    }

    fun charts(): List<CatalogEntry> = entries(request("/toplist", JSONObject()).optJSONArray("list"), CatalogKind.Playlists)
        .map { it.copy(isChart = true) }

    fun artistAlbumPage(id: Long, offset: Int): CatalogPage {
        val body = request("/artist/albums/$id", JSONObject().put("limit", ARTIST_ALBUM_PAGE_SIZE)
            .put("offset", offset).put("total", true))
        val albums = body.optJSONArray("hotAlbums") ?: throw IOException("网易云专辑列表响应不完整")
        val next = (offset + albums.length()).toString().takeIf { albums.length() > 0 && body.optBoolean("more") }
        return CatalogPage(entries(albums, CatalogKind.Albums), next)
    }

    fun collection(entry: CatalogEntry, checkActive: () -> Unit): List<Track> =
        collectionDetails(entry, checkActive).tracks

    fun collectionDetails(entry: CatalogEntry, checkActive: () -> Unit): CollectionDetails {
        val id = entry.id
        return when (entry.kind) {
            CatalogKind.Albums -> {
                val body = request("/v1/album/$id", JSONObject())
                val album = body.optJSONObject("album")
                val artist = album?.optJSONObject("artist")
                CollectionDetails(
                    tracks(body.optJSONArray("songs")), title = album?.stringOrNull("name"),
                    subtitle = artist?.stringOrNull("name"), artwork = album?.artworkUrl(),
                    avatar = artist?.artworkUrl(), releaseTime = album?.optLong("publishTime") ?: 0,
                )
            }
            CatalogKind.Artists -> {
                val body = request("/v1/artist/$id", JSONObject())
                val artist = body.optJSONObject("artist")
                CollectionDetails(
                    tracks(body.optJSONArray("hotSongs")), title = artist?.stringOrNull("name"),
                    subtitle = artist?.aliases(), artwork = artist?.artworkUrl(),
                    trackCount = artist?.optInt("musicSize", -1)?.takeIf { it >= 0 },
                    albumCount = artist?.optInt("albumSize", -1)?.takeIf { it >= 0 },
                )
            }
            CatalogKind.Playlists -> playlistDetails(id, entry.isChart, checkActive)
            CatalogKind.Songs -> CollectionDetails()
        }
    }

    internal fun chartPreview(id: Long, cookies: Map<String, String>, checkActive: () -> Unit): CollectionDetails =
        playlistDetails(id, chart = true, checkActive = checkActive, limit = 10, cookies = cookies)

    private fun playlistDetails(
        id: Long, chart: Boolean, checkActive: () -> Unit, limit: Int? = null,
        cookies: Map<String, String> = session,
    ): CollectionDetails {
        val playlist = request("/v6/playlist/detail", JSONObject().put("id", id).put("n", limit ?: 1000).put("s", 0), cookies)
            .optJSONObject("playlist") ?: throw IOException("网易云歌单详情响应不完整")
        val songs = resolvePlaylistTracks(playlist, limit) {
            checkActive()
            songDetails(it, cookies)
        }
        val creator = playlist.optJSONObject("creator")
        return CollectionDetails(
            songs, title = playlist.stringOrNull("name"), subtitle = creator?.stringOrNull("nickname"),
            artwork = playlist.artworkUrl(), avatar = creator?.artworkUrl(), playCount = playlist.optLong("playCount"),
            ranks = if (chart) playlist.optJSONArray("trackIds").objects().asSequence()
                .take(limit ?: Int.MAX_VALUE).mapIndexedNotNull { index, item ->
                item.string("id")?.let { key ->
                    key to ChartRank(index + 1, item.string("lr")?.toIntOrNull()?.let { if (it >= 0) it + 1 else 0 },
                        item.optDouble("ratio").takeIf(Double::isFinite))
                }
            }.toMap() else emptyMap(),
        )
    }

    internal fun resolvePlaylistTracks(
        playlist: JSONObject, limit: Int? = null, load: (List<Long>) -> List<Track>,
    ): List<Track> {
        val tracks = tracks(playlist.optJSONArray("tracks"))
        val references = playlist.optJSONArray("trackIds")
        val count = minOf(references?.length() ?: 0, limit ?: Int.MAX_VALUE)
        val ids = (0 until count).mapNotNull {
            references?.optJSONObject(it)?.optLong("id")?.takeIf { id -> id > 0 }
        }.distinct()
        if (ids.isEmpty()) return if (limit != null) tracks.take(limit) else tracks
        val byId = tracks.associateByTo(mutableMapOf(), Track::id)
        ids.filterNot { it.toString() in byId }.chunked(200).forEach { missing ->
            load(missing).forEach { byId.putIfAbsent(it.id, it) }
        }
        return ids.mapNotNull { byId[it.toString()] }
    }

    fun songDetails(ids: List<Long>, cookies: Map<String, String> = session): List<Track> {
        if (ids.isEmpty()) return emptyList()
        val rows = JSONArray(ids.map { JSONObject().put("id", it) })
        val body = request("/v3/song/detail", JSONObject().put("c", rows.toString()), cookies)
        return tracks(body.optJSONArray("songs") ?: throw IOException("网易云歌曲详情响应不完整"))
    }

    internal fun tracks(items: JSONArray?): List<Track> =
        (0 until (items?.length() ?: 0)).mapNotNull { index ->
            items?.optJSONObject(index)?.takeIf { it.optLong("id") > 0 }?.let(Track::fromNetease)
        }.distinctBy(Track::id)

    internal fun entries(
        items: JSONArray?, kind: CatalogKind, ownerID: Long? = null,
    ): List<CatalogEntry> =
        (0 until (items?.length() ?: 0)).mapNotNull { index ->
            val item = items?.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            val title = item.stringOrNull("name") ?: return@mapNotNull null
            val artists = item.optJSONArray("artists")
            val subtitle = (if (kind == CatalogKind.Artists) item.aliases() else null)
                ?: item.optJSONObject("artist")?.stringOrNull("name")
                ?: (0 until (artists?.length() ?: 0)).mapNotNull {
                    artists?.optJSONObject(it)?.stringOrNull("name")
                }.joinToString(" / ").takeIf(String::isNotBlank)
                ?: item.optJSONObject("creator")?.optString("nickname")
                ?: item.stringOrNull("updateFrequency").orEmpty()
            val creatorID = item.optLong("userId", item.optJSONObject("creator")?.optLong("userId") ?: 0L)
            CatalogEntry(id, title, subtitle, item.artworkUrl(), kind,
                owned = ownerID != null && creatorID == ownerID,
                likedList = item.optInt("specialType") == 5,
                playCount = item.optLong("playCount"), trackCount = item.optInt("size", item.optInt("trackCount")),
                releaseTime = item.optLong("publishTime"), releaseType = item.stringOrNull("subType"))
        }.distinctBy(CatalogEntry::id)

    private fun JSONObject.artworkUrl(): String? = sequenceOf("coverImgUrl", "picUrl", "cover", "avatarUrl", "avatar", "img1v1Url")
        .firstNotNullOfOrNull(::stringOrNull)?.replaceFirst("http://", "https://")

    private fun JSONObject.aliases(): String? {
        val aliases = optJSONArray("alias") ?: optJSONArray("alia") ?: return null
        return (0 until aliases.length()).mapNotNull { index -> aliases.optString(index).takeIf(String::isNotBlank) }
            .joinToString(" / ").takeIf(String::isNotBlank)
    }

    fun stream(id: Long): URI = stream(id, AudioQuality.Standard)

    fun stream(id: Long, quality: AudioQuality): URI = audioResource(id, quality).url

    fun audioResource(
        id: Long, quality: AudioQuality, highest: Boolean = false, exact: Boolean = false,
        output: AudioOutputCapabilities = PlaybackOutput.current, rejected: RejectedAudio = RejectedAudio(),
        duration: Long = 0,
    ): OfficialAudio {
        val cookies = session
        val order = if (exact && !highest) listOf(quality) else AudioQualityPolicy.order(MusicProvider.Netease, quality, highest)
        val candidates = AudioCandidates(order, rejected)
        for (tier in order) {
            val modes = if (tier == AudioQuality.Spatial) output.spatialTypes else listOf(null)
            for (mode in modes) {
                val variant = streamVariant(tier, mode)
                if (variant in rejected.variants) continue
                val resource = candidates.tryResource {
                    checkPlaybackAccount(cookies)
                    streamAudio(requestStream(id, tier, cookies, mode), id, tier, mode, output, duration)
                }
                candidates.offer(resource, fallback = tier == AudioQuality.Standard && !exact)
                if (candidates.canStop(tier)) break
            }
            if (candidates.canStop(tier)) break
        }
        checkPlaybackAccount(cookies)
        return candidates.result()
    }

    fun previewResource(id: Long, quality: AudioQuality = AudioQuality.Standard): OfficialAudio {
        val cookies = session
        // Trial playback has its own URL and must never be counted as a full tier.
        val item = requestStream(id, AudioQualityPolicy.order(null, quality, false).first(), cookies)
        val url = playbackAddress(item, id, preview = true)
        checkPlaybackAccount(cookies)
        return OfficialAudio(NeteaseCdn.preferred(url), null, bitrate = bitrateBps(item.optLong("br")),
            verified = false, preview = true)
    }

    private fun streamVariant(quality: AudioQuality, mode: String?) =
        "netease/${quality.wire}" + (mode?.let { "/$it" } ?: "")

    private fun checkPlaybackAccount(cookies: Map<String, String>) {
        checkAudioRequest()
        if (session != cookies) throw IOException("网易云账号已切换")
    }

    private fun streamAudio(
        item: JSONObject, id: Long, requested: AudioQuality, mode: String?,
        output: AudioOutputCapabilities, duration: Long,
    ): OfficialAudio? {
        val url = playbackAddress(item, id, preview = false)
        val bitrate = bitrateBps(item.optLong("br"))
        val actualLevel = AudioQuality.parse(item.string("level"))
        if (actualLevel?.isSpecial == true && actualLevel != requested) return null
        val (address, probe) = OfficialAudioProbe.netease(url, bitrate, duration.takeIf { it > 0 } ?: item.optLong("time"))
        if (probe.result == OfficialAudioProbe.Result.Forbidden ||
            duration > 0 && probe.duration?.let { !PlaybackDuration.matches(duration, it) } == true) return null
        val spec = probe.specification
        val actual = when (actualLevel) {
            AudioQuality.Master -> AudioQuality.Master.takeIf { spec?.lossless == true } ?: return null
            AudioQuality.Effect -> AudioQuality.Effect.takeIf { spec != null } ?: return null
            AudioQuality.Spatial -> {
                val servedMode = item.string("immerseType", "immerse_type") ?: mode
                val channels = spec?.channels ?: 0
                val minimum = if (servedMode == "c512" || servedMode == "c51") 6 else 1
                if (servedMode !in output.spatialTypes || channels !in minimum..output.channels) return null
                AudioQuality.Spatial
            }
            else -> probe.tier
        }
        // A request for a high tier may return an ordinary full stream. Rank
        // the actual stream and keep looking while a better tier is possible.
        return OfficialAudio(address, actual, probe.length ?: item.optLong("size").takeIf { it > 0 }, probe.bitrate,
            item.string("md5")?.takeIf { it.matches(Regex("[0-9A-Fa-f]{32}")) },
            verified = probe.result == OfficialAudioProbe.Result.Playable,
            tierCode = streamVariant(requested, mode), estimatedBitrate = probe.estimated, specification = spec,
            durationMs = probe.duration, responseMs = probe.responseMs)
    }

    private fun requestStream(id: Long, quality: AudioQuality, cookies: Map<String, String>, mode: String? = null): JSONObject {
        val path = "/song/enhance/player/url/v1"
        val payload = JSONObject().put("ids", "[$id]").put("level", quality.wire)
            .put("encodeType", "flac")
        if (quality == AudioQuality.Spatial && mode != null) payload.put("immerseType", mode)
        val response = try {
            request(path, payload, cookies, profile = IOS)
        } catch (error: NeteaseServiceError) {
            if (error.code != -460) throw error
            request(path, payload, cookies, profile = if (cookies.isEmpty()) emptyMap() else DESKTOP)
        }
        return response.optJSONArray("data").objects().firstOrNull { it.optLong("id") == id } ?: throw TrackUnavailable()
    }

    internal fun playbackAddress(item: JSONObject, id: Long, preview: Boolean): URI {
        val address = item.stringOrNull("url") ?: throw TrackUnavailable()
        val correctKind = if (preview) item.optJSONObject("freeTrialInfo") != null
        else item.isNull("freeTrialInfo")
        if (item.optLong("id", id) != id || item.optInt("code") != 200 || !correctKind) throw TrackUnavailable()
        val mediaUri = runCatching { URI(address.replaceFirst("http://", "https://")) }.getOrNull()
        return mediaUri?.takeIf { it.scheme == "https" && it.host != null } ?: throw TrackUnavailable()
    }

    fun download(track: Track, cookies: Map<String, String>, quality: AudioQuality = AudioQuality.Standard): DownloadResource {
        val id = track.id.toLongOrNull() ?: throw TrackUnavailable()
        val item = request("/song/enhance/download/url/v1", JSONObject().put("id", id)
            .put("level", quality.wire).put("immerseType", "c51"), cookies).optJSONObject("data")
            ?: throw TrackUnavailable()
        val md5 = item.stringOrNull("md5")?.takeIf { it.matches(Regex("[0-9A-Fa-f]{32}")) }
            ?: throw TrackUnavailable()
        val bytes = item.optLong("size").takeIf { it in 1..2_000_000_000L } ?: throw TrackUnavailable()
        val address = item.stringOrNull("url") ?: throw TrackUnavailable()
        val duration = item.optLong("time")
        val validDuration = duration > 0L || track.duration > 0L
        val mismatch = duration > 0 && track.duration > 0 &&
            kotlin.math.abs(duration - track.duration) > maxOf(2_000.0, track.duration * 0.03)
        if (item.optLong("id") != id || item.optInt("code") != 200 || !item.isNull("freeTrialInfo") ||
            !validDuration || mismatch) throw TrackUnavailable()
        val url = runCatching { URI(address.replaceFirst("http://", "https://")) }.getOrNull()
            ?.takeIf { it.scheme == "https" && it.host != null } ?: throw TrackUnavailable()
        return DownloadResource(url, bytes, md5)
    }

    fun artistLyricAliases(id: Long): List<String> =
        request("/v1/artist/$id", JSONObject()).optJSONObject("artist")
            ?.lyricAliases().orEmpty()

    fun lyrics(id: Long): TrackLyrics = NeteaseLyrics.load(id) { path, payload ->
        request(path, payload, profile = IOS + ("osver" to "18.0"),
            agent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148")
    }

    fun qualityOptions(id: Long, output: AudioOutputCapabilities, duration: Long): List<DetectedQuality> {
        val cookies = session
        var lastError: IOException? = null
        var responded = false
        val resources = buildList {
            for (tier in AudioQualityPolicy.highest) {
                val modes = if (tier == AudioQuality.Spatial) output.spatialTypes else listOf(null)
                for (mode in modes) {
                    checkPlaybackAccount(cookies)
                    val audio = try {
                        val item = requestStream(id, tier, cookies, mode)
                        responded = true
                        streamAudio(item, id, tier, mode, output, duration)
                    } catch (error: TrackUnavailable) {
                        responded = true
                        null
                    } catch (error: IOException) {
                        lastError = error
                        null
                    }
                    if (audio != null) {
                        add(audio)
                        if (audio.quality == tier && audio.specification?.hasDecoder() == true) break
                    }
                }
            }
        }
        checkPlaybackAccount(cookies)
        if (!responded) lastError?.let { throw it }
        return resources.qualityOptions()
    }

    internal fun parseQualityOptions(data: JSONObject): List<DetectedQuality> {
        val duration = data.optLong("dt").takeIf { it > 0 }
        val fields = listOf(
            AudioQuality.Standard to "l", AudioQuality.Higher to "m", AudioQuality.Extra to "h", AudioQuality.Lossless to "sq",
            AudioQuality.HiRes to "hr", AudioQuality.Effect to "je", AudioQuality.Spatial to "sk", AudioQuality.Master to "jm",
        )
        return fields.mapNotNull { (quality, field) ->
            val item = data.optJSONObject(field) ?: return@mapNotNull null
            val rate = item.optInt("br").takeIf { it > 0 }
            val size = item.optLong("size").takeIf { it > 0 }
            if (rate == null && size == null) return@mapNotNull null
            val estimate = if (size != null && duration != null) (size.toDouble() * 8000 / duration).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt() else null
            DetectedQuality(quality, rate ?: estimate, rate == null && estimate != null)
        }
    }

    internal fun request(
        path: String,
        payload: JSONObject,
        cookies: Map<String, String> = session,
        codes: IntRange = 200..200,
        profile: Map<String, String> = DESKTOP,
        agent: String = "NeteaseMusic 9.0.90/5038 (iPhone; iOS 16.2; zh_CN)",
        onHeaders: ((Map<String?, List<String>>) -> Unit)? = null,
    ): JSONObject {
        payload.put("e_r", false)
        val now = System.currentTimeMillis()
        val headers = if (profile.isEmpty()) cookies else profile +
            mapOf("requestId" to "%d_%04d".format(java.util.Locale.ROOT, now, (0..9999).random()),
                "deviceId" to deviceId, "buildver" to (now / 1000).toString(), "__csrf" to "") + cookies
        if (headers.isEmpty()) payload.remove("header") else payload.put("header", JSONObject(headers))
        val connection = URI("https://interface.music.163.com/eapi$path").toURL()
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("User-Agent", agent)
            connection.setRequestProperty("Referer", "https://music.163.com/")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            if (headers.isNotEmpty()) {
                connection.setRequestProperty("Cookie", headers.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
            val params = NeteaseCrypto.eapi("/api$path", payload.toString())
            val body = "params=${URLEncoder.encode(params, "UTF-8")}".toByteArray()
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("网易云音乐暂时无法访问（HTTP $status）")
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val code = response.optInt("code", 200)
            if (code !in codes) throw NeteaseServiceError(code)
            onHeaders?.invoke(connection.headerFields)
            return response
        } finally {
            connection.disconnect()
        }
    }

    private val DESKTOP = mapOf("os" to "pc", "appver" to "3.1.17.204416", "channel" to "netease",
        "osver" to "Microsoft-Windows-10-Professional-build-19045-64bit", "versioncode" to "140",
        "mobilename" to "", "resolution" to "1920x1080")
    private val IOS = mapOf("os" to "ios", "appver" to "9.0.90", "osver" to "16.2", "channel" to "distribution")
    private const val WEB_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
}

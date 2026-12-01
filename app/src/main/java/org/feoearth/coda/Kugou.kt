// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda's KugouMusicAPI.swift and the Beans-Music MIT reference.
package org.feoearth.coda

import org.json.JSONObject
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

    @Volatile var mid: String = UUID.randomUUID().toString().replace("-", "")
    @Volatile var credentials: Map<String, String> = emptyMap()

    fun search(keyword: String): List<Track> {
        val query = mapOf(
            "keyword" to keyword, "page" to "1", "pagesize" to "30", "platform" to "AndroidFilter",
            "privilegefilter" to "0", "area_code" to "1", "dopicfull" to "1", "iscorrection" to "1", "nocollect" to "0",
        )
        val official = runCatching {
            request("/v2/search/song", query, router = "complexsearch.kugou.com", useStandardProfile = true,
                account = emptyMap()).optJSONObject("data")?.rows("lists", "list", "info").orEmpty()
                .mapNotNull(::track)
        }.getOrDefault(emptyList())
        if (official.isNotEmpty()) return official.distinctBy(Track::id)
        return get("https://songsearch.kugou.com/song_search_v2", query, mapOf("User-Agent" to webUA))
            .optJSONObject("data")?.rows("lists", "list", "info").orEmpty().mapNotNull(::track).distinctBy(Track::id)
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
        if (id != null && token != null) return LoginPoll(803,
            mapOf("userid" to id, "token" to token, "nickname" to data.first("nickname", "nick", "username").orEmpty()))
        val code = when (data.optInt("status", response.optInt("status"))) { 2 -> 802; 3 -> 800; else -> 801 }
        return LoginPoll(code, emptyMap())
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
            CatalogEntry(listID, title, "", https(item.first("pic", "img", "image"))?.toString(),
                CatalogKind.Playlists, MusicProvider.Kugou, remoteKey = item.first("create_gid", "createGid")
                    ?.takeIf { it.matches(Regex("collection_[A-Za-z0-9_]{1,120}")) })
        }.distinctBy(CatalogEntry::id)
    }

    fun collection(entry: CatalogEntry): List<Track> {
        val tracks = mutableListOf<JSONObject>()
        val account = credentials
        val uid = account["userid"]?.toLongOrNull() ?: throw IOException("请登录酷狗音乐")
        val publicKey = entry.remoteKey
        for (page in 1..50) {
            val response = if (publicKey != null) request("/pubsongs/v2/get_other_list_file_nofilt",
                mapOf("global_collection_id" to publicKey, "begin_idx" to tracks.size.toString(), "pagesize" to "200",
                    "area_code" to "1", "plat" to "1", "type" to "1", "mode" to "1", "personal_switch" to "1",
                    "extend_fields" to "abtags,hot_cmt,popularization"), router = "pubsongs.service.kugou.com",
                useStandardProfile = true, account = emptyMap())
            else {
                val body = JSONObject().put("listid", entry.id.toString()).put("page", page).put("pagesize", 200)
                    .put("area_code", 1).put("show_relate_goods", 0).put("allplatform", 1).put("show_cover", 1)
                    .put("type", 0).put("userid", uid).put("token", account["token"])
                request("/v4/get_list_all_file", mapOf("listid" to entry.id.toString(), "page" to page.toString(),
                    "pagesize" to "200"), body, router = "cloudlist.service.kugou.com", account = account)
            }
            val code = response.optInt("error_code", response.optInt("code"))
            if (code !in listOf(0, 200) || response.optInt("status") != 1) throw IOException("酷狗歌单曲目读取失败")
            val data = response.optJSONObject("data") ?: response
            val rows = data.rows("songs", "songlist", "list", "info", "files")
            tracks += rows
            val total = data.optInt("count")
            if (rows.isEmpty() || if (total > 0) tracks.size >= total else rows.size < 200) break
        }
        return tracks.sortedBy { it.optInt("fsort", it.optInt("position")) }
            .mapNotNull(::track).distinctBy(Track::id)
    }

    fun stream(hash: String, albumAudio: String?, album: String?): URI =
        stream(hash, albumAudio, album, AudioQuality.Standard)

    fun stream(hash: String, albumAudio: String?, album: String?, quality: AudioQuality): URI {
        if (!hashFormat.matches(hash)) throw TrackUnavailable()
        val account = credentials
        val concept = account["token"] != null
        val user = account["userid"] ?: "0"
        val params = playbackParams(hash, albumAudio, album, account, if (concept) "3116" else "1005")
        val tiers = when {
            quality >= AudioQuality.HiRes -> listOf("high", "flac", "320", "128")
            quality == AudioQuality.Lossless -> listOf("flac", "320", "128")
            quality >= AudioQuality.Higher -> listOf("320", "128")
            else -> listOf("128")
        }
        for (tier in tiers) {
            val mobile = runCatching {
                request("/v5/url", params + ("quality" to tier), router = "trackercdngz.kugou.com",
                    account = account, useStandardProfile = !concept)
            }.getOrNull()
            playable(mobile)?.let { return it }
        }
        val web = get("https://wwwapi.kugou.com/yy/index.php", mapOf(
            "r" to "play/getdata", "hash" to hash.uppercase(Locale.ROOT), "appid" to "1014", "platid" to "4",
            "mid" to mid, "dfid" to "-", "userid" to user, "token" to account["token"].orEmpty(),
            "album_id" to album.orEmpty(), "album_audio_id" to albumAudio.orEmpty(),
        ), mapOf("User-Agent" to webUA, "Referer" to "https://www.kugou.com/"))
        return playable(web) ?: throw TrackUnavailable()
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
        val tier = when {
            quality >= AudioQuality.HiRes -> "high"
            quality == AudioQuality.Lossless -> "flac"
            quality >= AudioQuality.Higher -> "320"
            else -> "128"
        }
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
        var emptyResponse = false
        for (attempt in attempts) {
            val json = runCatching(attempt).getOrNull() ?: continue
            val data = json.optJSONObject("data") ?: json
            val fields = listOf("commentlist", "comments", "list", "comment", "hot_comment", "hot_comments")
            val items = fields.flatMap { data.optJSONArray(it).objects() }
            val rows = items.mapNotNull { item ->
                val likes = item.string("praisenum", "like_count", "liked_count", "likes")?.toIntOrNull() ?: 0
                commentRow(item.string("commentid", "comment_id", "id", "cid"),
                    item.string("nick", "nickname", "username", "user_name", "author"),
                    item.string("content", "comment_content", "commentContent", "text"), likes)
            }.distinctBy(SongComment::id)
            if (rows.isNotEmpty()) return CommentsPage(rows, (page + 1).toString().takeIf { rows.size >= 30 })
            emptyResponse = emptyResponse || fields.any(data::has)
        }
        if (emptyResponse) return CommentsPage(emptyList(), null)
        throw IOException("酷狗评论暂时无法读取")
    }

    fun lyrics(hash: String, albumAudio: String?, duration: Long, keyword: String): TrackLyrics {
        val query = mapOf("ver" to "1", "man" to "no", "client" to "android", "appid" to "1005",
            "clientver" to "20489", "hash" to hash.uppercase(Locale.ROOT), "album_audio_id" to albumAudio.orEmpty().ifBlank { "0" },
            "keyword" to keyword, "duration" to duration.toString(), "lrctxt" to "1")
        for (endpoint in listOf("/v1/search", "/search")) {
            val response = runCatching { get("https://lyrics.kugou.com$endpoint", query) }.getOrNull() ?: continue
            val candidates = response.rows("candidates").ifEmpty { response.optJSONObject("data")?.rows("candidates").orEmpty() }
            for (row in candidates.take(5)) {
                val id = row.first("id") ?: continue
                val key = row.first("accesskey") ?: continue
                if (row.first("language") == "纯音乐") return TrackLyrics("[00:00]纯音乐，请欣赏", "", "", "")
                val params = mapOf("ver" to "1", "client" to "android", "id" to id, "accesskey" to key, "charset" to "utf8")
                val timed = runCatching {
                    get("https://lyrics.kugou.com/download", params + ("fmt" to "krc"))
                        .first("content")?.let(KugouLyrics::decode)
                }.getOrNull()?.takeIf { it.timed.isNotBlank() }
                if (timed != null) return timed
                val content = runCatching {
                    get("https://lyrics.kugou.com/download", params + ("fmt" to "lrc"))
                        .first("content")?.let { String(Base64.getMimeDecoder().decode(it), Charsets.UTF_8) }
                }.getOrNull()?.takeIf(String::isNotBlank) ?: continue
                return TrackLyrics(content, "", "", "")
            }
        }
        return TrackLyrics("", "", "", "")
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

    private fun track(item: JSONObject): Track? {
        val hash = item.first("hash", "Hash", "file_hash", "FileHash", "audio_hash")?.takeIf(hashFormat::matches)
            ?: return null
        val name = item.first("filename", "FileName").orEmpty().split(" - ", limit = 2)
        val title = item.first("songname", "song_name", "name", "title") ?: name.last().takeIf(String::isNotBlank)
            ?: return null
        val artist = item.first("singername", "singer_name", "author_name", "artist", "h5_author_name")
            ?: name.first().takeIf { name.size == 2 }.orEmpty()
        val duration = item.first("timelength", "time_length", "duration", "interval")?.toLongOrNull() ?: 0L
        val artwork = item.first("pic", "img", "image", "cover", "album_sizable_cover", "sizable_cover")
            ?.replace("{size}", "300")
        return Track("kugou:${hash.lowercase(Locale.ROOT)}", title, artist,
            item.first("album_name", "albumname", "album").orEmpty(), https(artwork)?.toASCIIString(),
            if (duration > 1000) duration else duration * 1000,
            mediaMid = item.first("album_audio_id", "AlbumAudioID", "audio_id", "mixsongid"),
            providerToken = item.first("album_id", "albumid", "AlbumID"),
            providerSongID = item.first("mixsongid", "MixSongID", "mix_song_id"))
    }

    private fun request(
        path: String, query: Map<String, String>, body: JSONObject? = null,
        host: String = "https://gateway.kugou.com", router: String,
        useStandardProfile: Boolean = false, useWebProfile: Boolean = false,
        account: Map<String, String> = credentials,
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
        val headers = mapOf("User-Agent" to if (useWebProfile) webUA else mobileUA, "x-router" to router,
            "mid" to mid, "dfid" to "-", "clienttime" to time, "kg-rc" to "1", "kg-thash" to "5d816a0", "kg-rec" to "1",
            "kg-rf" to "B9EDA08A64250DEFFBCADDEE00F8F25F")
        return get(host + path, params + ("signature" to md5("$salt$key$bodyText$salt")), headers, bodyText)
    }

    private fun get(
        endpoint: String, query: Map<String, String>, headers: Map<String, String> = emptyMap(), body: String = "",
    ): JSONObject {
        val connection = URI("$endpoint?${form(query)}").toURL().openConnection() as HttpURLConnection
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
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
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

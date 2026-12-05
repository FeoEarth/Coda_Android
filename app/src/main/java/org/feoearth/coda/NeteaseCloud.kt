package org.feoearth.coda

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.Locale

internal data class CloudSong(val cloudId: Long, val track: Track)

internal data class NeteaseCloudSnapshot(val songs: List<CloudSong>, val size: Long?, val capacity: Long?)

internal object NeteaseCloud {
    suspend fun list(uid: Long, cookies: Map<String, String>): NeteaseCloudSnapshot {
        val checkSession = sessionGuard(uid, cookies)
        return fetch(uid) { offset, limit ->
            checkSession()
            Netease.request("/v1/cloud/get", JSONObject().put("offset", offset).put("limit", limit), cookies)
                .also { checkSession() }
        }
    }

    internal fun fetch(owner: Long? = null, page: (offset: Int, limit: Int) -> JSONObject): NeteaseCloudSnapshot {
        val limit = 100
        val songs = linkedMapOf<Long, CloudSong>()
        var size: Long? = null
        var capacity: Long? = null
        var offset = 0
        do {
            val result = page(offset, limit)
            val rows = result.optJSONArray("data") ?: throw IOException("网易云盘响应缺少歌曲列表")
            size = result.optLong("size", -1).takeIf { it >= 0 } ?: size
            capacity = result.optLong("maxSize", -1).takeIf { it > 0 } ?: capacity
            val previous = songs.size
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val song = cloudSong(row, owner) ?: continue
                songs.putIfAbsent(song.cloudId, song)
            }
            val more = result.optBoolean("hasMore", rows.length() >= limit)
            if (more && (songs.size == previous || rows.length() > Int.MAX_VALUE - offset)) {
                throw IOException("网易云盘列表无法继续翻页")
            }
            offset += rows.length()
        } while (more)
        return NeteaseCloudSnapshot(songs.values.toList(), size, capacity)
    }

    private fun cloudSong(row: JSONObject, owner: Long?): CloudSong? {
        val simple = row.optJSONObject("simpleSong")
        val privateCloud = row.optJSONObject("privateCloud")
        val id = row.optLong("songId").takeIf { it > 0 }
            ?: privateCloud?.optLong("songId")?.takeIf { it > 0 }
            ?: simple?.optLong("id")?.takeIf { it > 0 }
            ?: return null
        val song = simple?.takeIf { it.optLong("id") > 0 }?.let(Track::fromNetease)
        val name = row.string("songName") ?: privateCloud?.string("song") ?: song?.title
        val artist = row.string("artist") ?: privateCloud?.string("artist") ?: song?.artist.orEmpty()
        return CloudSong(id, (song ?: Track(id.toString(), "", "")).copy(
            title = name?.ifBlank { "未知歌曲" } ?: "未知歌曲", artist = artist,
            privateCloud = true, cloudAccount = owner?.toString(),
        ))
    }

    fun delete(id: Long, cookies: Map<String, String>) {
        require(id > 0)
        val result = Netease.request("/cloud/del", JSONObject().put("songIds", "[$id]"), cookies)
        if (result.optInt("code", -1) != 200) throw IOException("网易云盘未确认删除")
    }

    // The app stages a stable input and binds each transport step to the selecting account.
    suspend fun upload(context: Context, uri: Uri, uid: Long, cookies: Map<String, String>) {
        val checkSession = sessionGuard(uid, cookies)
        fun request(path: String, body: JSONObject): JSONObject {
            checkSession()
            return Netease.request(path, body, cookies).also { checkSession() }
        }
        checkSession()
        val source = stage(context, uri, checkSession)
        try {
            val check = request("/cloud/upload/check", JSONObject().put("bitrate", "999000").put("ext", "")
                .put("length", source.file.length()).put("md5", source.md5).put("songId", "0").put("version", 1))
            val needsFile = when (check.string("needUpload")?.lowercase(Locale.ROOT)) {
                "true", "1" -> true
                "false", "0" -> false
                else -> throw IOException("网易云盘预检查结果无效")
            }
            val songId = check.string("songId") ?: throw IOException("网易云盘未返回上传标识")
            val bucket = "jd-musicrep-privatecloud-audio-public"
            val tokenBody = JSONObject().put("bucket", "").put("ext", source.extension).put("filename", source.stem)
                .put("local", false).put("nos_product", 3).put("type", "audio").put("md5", source.md5)
            val meta = request("/nos/token/alloc", tokenBody).optJSONObject("result")
            val resource = meta?.string("resourceId") ?: throw IOException("网易云盘未返回资源标识")
            if (needsFile) {
                tokenBody.put("bucket", bucket)
                checkSession()
                val reply = Netease.webRequest("/nos/token/alloc", tokenBody, cookies, allowEmpty = true)
                checkSession()
                val result = (if (reply.length() == 0) request("/nos/token/alloc", tokenBody) else reply)
                    .optJSONObject("result")
                val objectKey = result?.string("objectKey") ?: throw IOException("网易云盘未返回对象标识")
                val credential = result.string("token") ?: throw IOException("网易云盘未返回上传凭证")
                transfer(source, bucket, objectKey, credential, checkSession)
            }
            val info = request("/upload/cloud/info/v2", JSONObject().put("md5", source.md5).put("songid", songId)
                .put("filename", source.filename).put("song", source.title).put("artist", source.artist)
                .put("album", source.album).put("bitrate", "999000").put("resourceId", resource))
            val publishedId = info.string("songId")?.takeUnless { it == "0" }
                ?: throw IOException("网易云盘未返回发布标识")
            val published = request("/cloud/pub/v2", JSONObject().put("songid", publishedId))
            if (published.optInt("code", -1) != 200) throw IOException("网易云盘未确认发布")
        } finally {
            source.file.delete()
        }
    }

    private suspend fun sessionGuard(uid: Long, cookies: Map<String, String>): () -> Unit {
        val coroutine = currentCoroutineContext()
        return {
            coroutine.ensureActive()
            if (Netease.activeAccountID != uid || Netease.session != cookies) {
                throw CancellationException("网易云账号已切换")
            }
        }
    }

    private data class UploadFile(
        val file: File, val filename: String, val extension: String, val stem: String, val md5: String,
        val title: String, val artist: String, val album: String,
    )

    private fun stage(context: Context, uri: Uri, checkSession: () -> Unit): UploadFile {
        val resolver = context.contentResolver
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf(String::isNotBlank) ?: "music"
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z0-9]{1,10}")) }.orEmpty()
        val title = filename.substringBeforeLast('.').ifBlank { "music" }
        val stem = title.filterNot(Char::isWhitespace).replace('.', '_').ifBlank { "music" }
        val temp = File.createTempFile("cloud-upload-", ".audio", context.cacheDir)
        try {
            val hash = MessageDigest.getInstance("MD5")
            val source = resolver.openInputStream(uri) ?: throw IOException("无法读取音频文件")
            source.use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkSession()
                        val count = input.read(buffer)
                        if (count < 0) break
                        hash.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (temp.length() == 0L) throw IOException("请选择有效的音频文件")
            val md5 = hash.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            val tags = MediaMetadataRetriever()
            try {
                tags.setDataSource(temp.absolutePath)
                fun extract(key: Int) = tags.extractMetadata(key)?.takeIf(String::isNotBlank)
                if (extract(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") {
                    throw IOException("请选择有效的音频文件")
                }
                return UploadFile(temp, filename, ext, stem, md5,
                    extract(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: title,
                    extract(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "未知歌手",
                    extract(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: "未知专辑")
            } finally {
                tags.release()
            }
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    private fun transfer(source: UploadFile, bucket: String, key: String, token: String, checkSession: () -> Unit) {
        val discovery = "https://wanproxy.127.net/lbs".toHttpUrl().newBuilder()
            .addQueryParameter("version", "1.0").addQueryParameter("bucketname", bucket).build()
        checkSession()
        val list = connection(discovery.toString()) { request ->
            if (request.responseCode !in 200..299) throw IOException("无法获取云盘上传服务器")
            request.inputStream.bufferedReader().use { JSONObject(it.readText()) }.optJSONArray("upload")
        } ?: throw IOException("无法获取云盘上传服务器")
        val candidates = (0 until list.length()).map { list.optString(it) }
        val target = uploadTarget(candidates, bucket, key) ?: throw IOException("上传服务器地址无效")
        checkSession()
        connection(target) { request ->
            request.requestMethod = "POST"
            request.connectTimeout = 12_000
            request.readTimeout = 60_000
            request.doOutput = true
            request.setRequestProperty("x-nos-token", token)
            request.setRequestProperty("Content-MD5", source.md5)
            request.setRequestProperty("Content-Type", "application/octet-stream")
            request.setFixedLengthStreamingMode(source.file.length())
            source.file.inputStream().use { input ->
                request.outputStream.use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkSession()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            checkSession()
            if (request.responseCode !in 200..299) throw IOException("云盘文件传输失败（HTTP ${request.responseCode}）")
            val receipt = request.inputStream.bufferedReader().use { it.readText() }
            val error = runCatching { JSONObject(receipt).optInt("errCode") }.getOrDefault(0)
            if (error != 0) throw IOException("云盘文件传输失败")
        }
        checkSession()
    }

    internal fun uploadTarget(hosts: List<String>, bucket: String, key: String): String? =
        hosts.firstNotNullOfOrNull { address ->
            val host = address.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.host
            if (host == null || !(host == "127.net" || host.endsWith(".127.net") || host.endsWith(".netease.com"))) {
                return@firstNotNullOfOrNull null
            }
            "https://$host".toHttpUrl().newBuilder().addPathSegment(bucket).addPathSegment(key)
                .addQueryParameter("offset", "0").addQueryParameter("complete", "true")
                .addQueryParameter("version", "1.0").build().toString()
        }

    private fun <T> connection(url: String, use: (HttpURLConnection) -> T): T {
        val request = java.net.URI(url).toURL().openConnection() as HttpURLConnection
        request.instanceFollowRedirects = false
        request.connectTimeout = 8_000
        request.readTimeout = 12_000
        try {
            return use(request)
        } finally {
            request.disconnect()
        }
    }
}

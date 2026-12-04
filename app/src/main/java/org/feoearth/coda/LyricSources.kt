// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

enum class LyricSource(val label: String) {
    Automatic("自动优选"),
    Netease("网易云音乐"),
    QQ("QQ 音乐"),
    Kugou("酷狗音乐"),
    Bodian("波点音乐"),
    Qishui("汽水音乐"),
    Lrclib("LRCLIB"),
    Embedded("内嵌歌词"),
    Sidecar("同名歌词文件"),
    Imported("手动导入"),
    ;

    companion object {
        internal val online = listOf(QQ, Kugou, Netease, Bodian, Qishui, Lrclib)
        internal fun native(track: Track): LyricSource? = if (track.localUri != null) null else when (track.playbackProvider) {
            MusicProvider.Netease -> Netease
            MusicProvider.QQ -> QQ
            MusicProvider.Kugou -> Kugou
            MusicProvider.Bodian -> Bodian
            MusicProvider.Qishui -> Qishui
            null -> null
        }
    }
}

internal data class LyricHit(val source: LyricSource, val recording: Track, val payload: TrackLyrics? = null)

internal interface LyricGateway {
    suspend fun search(source: LyricSource, keyword: String): List<LyricHit>
    suspend fun fetch(hit: LyricHit): TrackLyrics
    suspend fun artistAliases(id: Long): List<String>
}

internal class ProviderLyricGateway : LyricGateway {
    private val calls = Semaphore(3)

    override suspend fun search(source: LyricSource, keyword: String): List<LyricHit> = call {
        if (source == LyricSource.Lrclib) return@call lrclibSearch(keyword)
        val songs = when (source) {
            LyricSource.Netease -> Netease.search(keyword, CatalogKind.Songs, limit = 20).tracks
            LyricSource.QQ -> {
                try {
                    QQMusic.searchCatalog(keyword, CatalogKind.Songs).tracks.ifEmpty { QQMusic.search(keyword) }
                } catch (_: IOException) {
                    QQMusic.search(keyword)
                }
            }
            LyricSource.Kugou -> Kugou.search(keyword)
            LyricSource.Bodian -> Bodian.search(keyword, CatalogKind.Songs).tracks
            LyricSource.Qishui -> Qishui.lyricSearch(keyword)
            else -> emptyList()
        }
        songs.take(30).map { LyricHit(source, it) }
    }

    override suspend fun fetch(hit: LyricHit): TrackLyrics {
        hit.payload?.let { return it }
        val track = hit.recording
        val id = track.id.substringAfter(':', track.id)
        return call {
            when (hit.source) {
                LyricSource.Netease -> Netease.lyrics(id.toLongOrNull() ?: throw IOException("无效的网易云歌曲"))
                LyricSource.QQ -> QQMusic.lyrics(id, track.providerSongID?.toLongOrNull())
                LyricSource.Kugou -> Kugou.lyrics(id, track.mediaMid, track.duration, "${track.title} ${track.artist}")
                LyricSource.Bodian -> Bodian.lyrics(id)
                LyricSource.Qishui -> Qishui.lyrics(id)
                LyricSource.Lrclib -> {
                    val key = id.toLongOrNull() ?: throw IOException("无效的 LRCLIB 歌词")
                    lrclibRow(JSONObject(requestLrclib("get/$key")))?.payload ?: TrackLyrics("", "", "", "")
                }
                else -> error("Local lyrics are handled by LocalLyrics")
            }
        }
    }

    override suspend fun artistAliases(id: Long): List<String> = call { Netease.artistLyricAliases(id) }

    private suspend fun <T> call(block: () -> T): T = calls.withPermit {
        withTimeout(12_000) { runInterruptible(Dispatchers.IO, block) }
    }

    private fun lrclibSearch(keyword: String): List<LyricHit> =
        JSONArray(requestLrclib("search?q=${URLEncoder.encode(keyword, "UTF-8")}")).objects().take(30).mapNotNull(::lrclibRow)

    private fun lrclibRow(row: JSONObject): LyricHit? {
        val title = row.string("trackName", "name") ?: return null
        val artist = row.string("artistName") ?: return null
        val id = row.optLong("id").takeIf { it > 0 } ?: return null
        val duration = row.optDouble("duration", 0.0).takeIf { it in .001..86_400.0 } ?: 0.0
        val track = Track("lrclib:$id", title, artist, row.optString("albumName"), duration = (duration * 1000).toLong())
        val lyric = row.string("syncedLyrics", "plainLyrics").orEmpty()
        return LyricHit(LyricSource.Lrclib, track, TrackLyrics(lyric, "", "", "", row.optBoolean("instrumental")))
    }

    private fun requestLrclib(path: String): String {
        val connection = URI("https://lrclib.net/api/$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Coda Android (https://github.com/FeoEarth/Coda_Android)")
            val status = connection.responseCode
            if (status == 404) return if (path.startsWith("search")) "[]" else "{}"
            if (status != 200) throw IOException("LRCLIB 暂时不可用")
            return connection.inputStream.use { readLyricBytes(it, 1_048_576).toString(Charsets.UTF_8) }
        } finally {
            connection.disconnect()
        }
    }
}

internal fun readLyricBytes(input: java.io.InputStream, limit: Int = 2 * 1024 * 1024): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val count = input.read(buffer)
        if (count < 0) break
        if (output.size() + count > limit) throw IOException("歌词数据过大")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

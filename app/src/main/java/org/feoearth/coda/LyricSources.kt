// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

enum class LyricSource(val label: String, val idPrefix: String) {
    Automatic("自动优选", ""),
    Netease("网易云音乐", "netease"),
    QQ("QQ 音乐", "qq"),
    Kugou("酷狗音乐", "kugou"),
    Bodian("波点音乐", "bodian"),
    Qishui("汽水音乐", "qishui"),
    Lrclib("LRCLIB", "lrclib"),
}

internal object LyricSources {
    suspend fun load(track: Track, source: LyricSource): List<LyricLine> {
        if (source != LyricSource.Automatic) return fromSource(track, source)
        if (track.localUri != null) return emptyList()
        val own = LyricSource.entries.firstOrNull { it.idPrefix == track.id.substringBefore(':', "netease") }
        val direct = own?.let { available(track, it) }.orEmpty()
        if (direct.isNotEmpty()) return direct
        return supervisorScope {
            val alternatives = LyricSource.entries.filter {
                it != LyricSource.Automatic && it != own && it != LyricSource.Qishui
            }
            alternatives.map { candidate -> async(Dispatchers.IO) { available(track, candidate) } }
                .map { it.await() }.maxByOrNull { lyrics -> lyrics.count { it.syllables.isNotEmpty() } * 2 + lyrics.size }
                .orEmpty()
        }
    }

    private fun available(track: Track, source: LyricSource): List<LyricLine> = try {
        fromSource(track, source)
    } catch (error: CancellationException) {
        throw error
    } catch (_: IOException) {
        emptyList()
    } catch (_: org.json.JSONException) {
        emptyList()
    }

    private fun fromSource(track: Track, source: LyricSource): List<LyricLine> {
        val direct = track.localUri == null && track.id.substringBefore(':', "netease") == source.idPrefix
        val candidate = when {
            source == LyricSource.Lrclib -> return lrclib(track)
            direct -> track
            track.duration <= 0 || track.artist.isBlank() -> return emptyList()
            else -> {
                val keyword = "${track.title} ${track.artist.substringBefore(" / ")}"
                val hits = when (source) {
                    LyricSource.Netease -> Netease.search(keyword, CatalogKind.Songs).tracks
                    LyricSource.QQ -> QQMusic.search(keyword)
                    LyricSource.Kugou -> Kugou.search(keyword)
                    LyricSource.Bodian -> Bodian.search(keyword, CatalogKind.Songs).tracks
                    else -> return emptyList()
                }
                TrackMatch.find(track, hits.take(20)) ?: return emptyList()
            }
        }
        val id = candidate.id.substringAfter(':', candidate.id)
        val payload = when (source) {
            LyricSource.Netease -> Netease.lyrics(id.toLongOrNull() ?: return emptyList())
            LyricSource.QQ -> QQMusic.lyrics(id, candidate.providerSongID?.toLongOrNull())
            LyricSource.Kugou -> Kugou.lyrics(id, candidate.mediaMid, candidate.duration, "${candidate.title} ${candidate.artist}")
            LyricSource.Bodian -> Bodian.lyrics(id)
            LyricSource.Qishui -> Qishui.lyrics(id)
            else -> return emptyList()
        }
        return if (payload.instrumental) listOf(LyricLine(0, "纯音乐"))
            else Lyrics.parse(payload.original, payload.translation, payload.timed, payload.romanization)
    }

    private fun lrclib(track: Track): List<LyricLine> {
        if (track.duration <= 0 || track.artist.isBlank()) return emptyList()
        val query = mapOf("track_name" to track.title, "artist_name" to track.artist.substringBefore(" / "))
            .entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val connection = URI("https://lrclib.net/api/search?$query").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Coda Android (https://github.com/FeoEarth/Coda_Android)")
            if (connection.responseCode != 200) throw IOException("LRCLIB 暂时不可用")
            val data = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var count = input.read(buffer)
                while (count != -1) {
                    if (output.size() + count > 1_048_576) throw IOException("歌词响应过大")
                    output.write(buffer, 0, count)
                    count = input.read(buffer)
                }
                output.toByteArray()
            }
            val results = JSONArray(data.toString(Charsets.UTF_8)).objects().mapNotNull { row ->
                val title = row.string("trackName", "name") ?: return@mapNotNull null
                val artist = row.string("artistName") ?: return@mapNotNull null
                val lyric = row.string("syncedLyrics") ?: return@mapNotNull null
                val duration = row.optDouble("duration", 0.0).takeIf { it in 0.001..86400.0 } ?: return@mapNotNull null
                val candidate = Track(row.optString("id"), title, artist, row.optString("albumName"), null, (duration * 1000).toLong())
                candidate to lyric
            }
            val match = TrackMatch.find(track, results.map { it.first }) ?: return emptyList()
            return Lyrics.parse(results.first { it.first == match }.second, "", "", "")
        } finally {
            connection.disconnect()
        }
    }
}

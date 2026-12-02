// SPDX-License-Identifier: AGPL-3.0-or-later
// Follows Coda's official → custom → other platforms playback order.
package org.feoearth.coda

import java.net.URI
import java.text.Normalizer
import java.util.Locale

internal data class AlternateStream(val url: URI, val referer: String)

internal object TrackMatch {
    fun find(track: Track, candidates: List<Track>): Track? {
        val title = normalized(track.title)
        val artists = artistNames(track.artist)
        if (title.isEmpty() || artists.isEmpty() || track.duration <= 0) return null
        val window = maxOf(2_000L, track.duration / 30).coerceAtMost(8_000L)
        return candidates.firstOrNull { item ->
            normalized(item.title) == title &&
                item.duration > 0 && kotlin.math.abs(item.duration - track.duration) <= window &&
                artistNames(item.artist) == artists
        }
    }

    private fun artistNames(value: String): Set<String> =
        value.split(Regex("\\s+/\\s+|[、；;]")).map(::normalized).filter(String::isNotEmpty).toSet()

    private fun normalized(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .filter(Char::isLetterOrDigit)
}

internal object AlternatePlayback {
    fun resolve(track: Track, provider: MusicProvider, quality: AudioQuality): AlternateStream? {
        if (!track.canMatchPlaybackSource()) return null
        val keyword = "${track.title} ${track.artist.substringBefore(" / ")}"
        val matches = when (provider) {
            MusicProvider.Netease -> Netease.search(keyword, CatalogKind.Songs).tracks
            MusicProvider.QQ -> QQMusic.search(keyword)
            MusicProvider.Kugou -> Kugou.search(keyword)
            MusicProvider.Bodian -> Bodian.search(keyword, CatalogKind.Songs).tracks
            MusicProvider.Qishui -> emptyList()
        }
        val candidate = TrackMatch.find(track, matches.take(12)) ?: return null
        if (Thread.currentThread().isInterrupted) return null
        val id = candidate.id.substringAfter(':', candidate.id)
        return when (provider) {
            MusicProvider.Netease -> AlternateStream(Netease.stream(id.toLong(), quality), "https://music.163.com/")
            MusicProvider.QQ -> AlternateStream(QQMusic.stream(id, candidate.mediaMid, quality), "https://y.qq.com/")
            MusicProvider.Kugou -> AlternateStream(
                Kugou.stream(id, candidate.mediaMid, candidate.providerToken, quality), "https://www.kugou.com/",
            )
            MusicProvider.Bodian -> AlternateStream(Bodian.stream(id, candidate.providerToken, quality), "https://bodian-oia.kuwo.cn/")
            MusicProvider.Qishui -> null
        }
    }
}

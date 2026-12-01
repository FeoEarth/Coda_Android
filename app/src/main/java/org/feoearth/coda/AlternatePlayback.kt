// SPDX-License-Identifier: AGPL-3.0-or-later
// Follows Coda's official → custom → other platforms playback order.
package org.feoearth.coda

import java.net.URI
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    private val executor = Executors.newFixedThreadPool(4) { command ->
        Thread(command, "Coda-alternate-stream").apply { isDaemon = true }
    }

    fun resolve(track: Track): AlternateStream? {
        if (track.localUri != null || track.duration <= 0 || track.artist.isBlank() || track.title.isBlank()) return null
        val current = track.id.substringBefore(':', "netease")
        val lookup = "${track.title} ${track.artist.substringBefore(" / ")}"
        val alternatives = listOf("netease", "qq", "kugou", "bodian").filterNot { it == current }
        val responses = ExecutorCompletionService<AlternateStream?>(executor)
        val tasks = alternatives.map { source ->
            responses.submit(java.util.concurrent.Callable { runCatching { findStream(source, lookup, track) }.getOrNull() })
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        try {
            for (index in tasks.indices) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) return null
                val response = responses.poll(remaining, TimeUnit.NANOSECONDS) ?: return null
                response.get()?.let { return it }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            tasks.forEach { it.cancel(true) }
        }
        return null
    }

    private fun findStream(source: String, keyword: String, original: Track): AlternateStream? {
        val matches = when (source) {
            "netease" -> Netease.search(keyword, CatalogKind.Songs).tracks
            "qq" -> QQMusic.search(keyword)
            "kugou" -> Kugou.search(keyword)
            "bodian" -> Bodian.search(keyword, CatalogKind.Songs).tracks
            else -> emptyList()
        }
        val candidate = TrackMatch.find(original, matches.take(12)) ?: return null
        if (Thread.currentThread().isInterrupted) return null
        val id = candidate.id.substringAfter(':', candidate.id)
        return when (source) {
            "netease" -> AlternateStream(Netease.stream(id.toLong()), "https://music.163.com/")
            "qq" -> AlternateStream(QQMusic.stream(id, candidate.mediaMid), "https://y.qq.com/")
            "kugou" -> AlternateStream(Kugou.stream(id, candidate.mediaMid, candidate.providerToken), "https://www.kugou.com/")
            "bodian" -> AlternateStream(Bodian.stream(id, candidate.providerToken), "https://bodian-oia.kuwo.cn/")
            else -> null
        }
    }
}

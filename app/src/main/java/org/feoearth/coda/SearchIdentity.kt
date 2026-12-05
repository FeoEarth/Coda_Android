// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda v0.1.5 SearchIdentity.swift.
package org.feoearth.coda

import java.util.Locale
import kotlin.math.abs

internal class SearchIdentity private constructor(
    private val kind: CatalogKind,
    private val title: String,
    private val editions: Set<String>,
    private val credits: List<Set<String>>,
    private val album: String = "",
    private val duration: Long = 0,
    private val size: Int = 0,
) {
    val buckets: Set<String> get() = if (kind == CatalogKind.Artists) credits.first() else setOf(title)

    fun matches(other: SearchIdentity): Boolean {
        if (kind != other.kind || title != other.title || editions != other.editions) return false
        if (kind == CatalogKind.Artists) return credits.first().any(other.credits.first()::contains)
        if (credits.none { it.any(other.credits.first()::contains) } ||
            other.credits.none { it.any(credits.first()::contains) }) return false
        return if (kind == CatalogKind.Songs) {
            val tolerance = if ("live" in editions) 1000 else 3000
            album == other.album && duration > 0 && other.duration > 0 && abs(duration - other.duration) <= tolerance
        } else {
            val small = minOf(size, other.size)
            val large = maxOf(size, other.size)
            small <= 0 || if (large - small <= 2) small > 1 || large == 1 else small >= large * .7
        }
    }

    companion object {
        private val decorated = Regex("""\p{So}|[\p{IsHan}][.。·,，'~_\-]+\s*$""")
        private val creditSeparator = Regex("""\s*/\s*|[、,，;&＆]""")
        private val edition = Regex("""(版|本|ver|version|mix|remaster(ed)?|deluxe|edition)$|^(part|pt|vol|disc)?\d+$|^第.+[集章部季辑期]""")
        private val plain = setOf("原版", "正式版", "完整版", "专辑版", "albumversion", "originalversion")

        fun song(track: Track): SearchIdentity? {
            val album = base(track.album)
            if (album.isEmpty()) return null
            val artists = LyricMatching.artists(track).flatMap { credit(it.name, it.aliases) }
            return make(CatalogKind.Songs, track.title, artists, album, track.duration)
        }

        fun collection(entry: CatalogEntry): SearchIdentity? = when (entry.kind) {
            CatalogKind.Artists -> spellings(entry.title).takeIf { it.isNotEmpty() && !decorated.containsMatchIn(entry.title) }
                ?.let { SearchIdentity(entry.kind, "", emptySet(), listOf(it)) }
            CatalogKind.Albums -> make(entry.kind, entry.title, credit(entry.subtitle), size = entry.trackCount)
            else -> null
        }

        private fun base(text: String) = LyricTitle(text).base.ifEmpty { LyricTextIdentity.key(text) }

        private fun make(kind: CatalogKind, raw: String, credits: List<Set<String>>,
            album: String = "", duration: Long = 0, size: Int = 0): SearchIdentity? {
            val title = LyricTitle(raw)
            val name = title.base.ifEmpty { LyricTextIdentity.key(raw) }
            if (name.isEmpty() || credits.isEmpty()) return null
            val editions = title.versions + title.annotations.filter { edition.containsMatchIn(it) && it !in plain } +
                title.variantDetails.flatMap { (tag, names) -> names.map { "$tag:$it" } }
            return SearchIdentity(kind, name, editions, credits, album, duration, size)
        }

        private fun credit(name: String, aliases: List<String> = emptyList()): List<Set<String>> {
            val parts = creditSeparator.split(name).map(String::trim).filter(String::isNotEmpty)
            return (if (parts.size > 1) parts + name else parts).mapIndexed { index, part ->
                spellings(part) + if (index == 0) aliases.flatMap(::spellings) else emptyList()
            }.filter(Set<String>::isNotEmpty)
        }

        private fun spellings(name: String): Set<String> {
            if (decorated.containsMatchIn(name)) return setOf(name.trim().lowercase(Locale.ROOT))
            val outside = StringBuilder()
            val inside = StringBuilder()
            var depth = 0
            for (char in name) when {
                char in "(（[【" -> { depth++; inside.append(' ') }
                char in ")）]】" -> depth = (depth - 1).coerceAtLeast(0)
                depth > 0 -> inside.append(char)
                else -> outside.append(char)
            }
            return listOf(name, outside.toString(), inside.toString()).map(LyricTextIdentity::artist)
                .filter(String::isNotEmpty).toSet()
        }
    }
}

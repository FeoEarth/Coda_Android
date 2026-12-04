// SPDX-License-Identifier: AGPL-3.0-or-later
// Recording identity and score weights adapted from Coda's LyricsMatching.swift and LyricsTitle.swift.
package org.feoearth.coda

import java.util.Locale
import kotlin.math.abs

internal class LyricTitle(raw: String) {
    val searchTitle: String
    val base: String
    val versions: Set<String>
    val variantDetails: Map<String, Set<String>>
    private val annotations: List<String>

    init {
        val outside = StringBuilder()
        val inside = StringBuilder()
        val segments = mutableListOf<String>()
        var depth = 0
        for (char in raw) when {
            char in "([（【〔" -> {
                if (depth++ > 0) inside.append(char)
            }
            char in ")]）】〕" && depth > 0 -> {
                if (--depth == 0) {
                    segments += inside.toString()
                    inside.clear()
                } else inside.append(char)
            }
            depth > 0 -> inside.append(char)
            else -> outside.append(char)
        }
        if (inside.isNotEmpty()) outside.append(inside)
        var title = outside.toString().trim()
        val suffix = suffixStart.find(title)
        if (suffix != null) {
            segments += title.substring(suffix.range.last + 1)
            title = title.substring(0, suffix.range.first).trim()
        }
        searchTitle = title.ifBlank { raw.trim() }
        base = LyricTextIdentity.key(searchTitle)
        val tags = mutableSetOf<String>()
        val names = mutableListOf<String>()
        val details = mutableMapOf<String, MutableSet<String>>()
        for (part in segments) {
            val normalized = LyricTextIdentity.simplified(part).lowercase(Locale.ROOT)
            val found = versionPatterns.filterValues { it.containsMatchIn(normalized) }.keys
            if (found.isEmpty() && !nonName.containsMatchIn(normalized)) names += LyricTextIdentity.key(part)
            tags += found
            if (found.size == 1) {
                val tag = found.single()
                val modifier = when (tag) {
                    "live" -> liveYear.find(normalized)?.value.orEmpty()
                    "remix", "dj" -> LyricTextIdentity.key(versionPatterns.getValue(tag)
                        .replace(normalized, "").replace(genericVersionLabel, ""))
                    "speed" -> speed.find(normalized)?.groupValues?.get(1).orEmpty()
                    else -> ""
                }
                if (modifier.isNotEmpty()) details.getOrPut(tag, ::mutableSetOf).add(modifier)
            }
        }
        versions = tags
        variantDetails = details
        annotations = names.filter(String::isNotEmpty)
    }

    fun names(aliases: List<String> = emptyList()): Set<String> =
        (listOf(base) + annotations + aliases.map { LyricTitle(it).base }).filter(String::isNotEmpty).toSet()

    companion object {
        private val suffixStart = Regex("""\s+[-–—－]\s+|\s+(?:feat\.?|ft\.?|featuring)\s+""", RegexOption.IGNORE_CASE)
        private val liveYear = Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")
        private val speed = Regex("""(\d+(?:\.\d+)?)\s*[x×]""")
        private val genericVersionLabel = Regex("""\b(?:ver|version|official)\b|版本|版""")
        private val nonName = Regex("""电影|电视剧|主题曲|插曲|片头曲|片尾曲|より|feat\.?|^from\s""")
        private val versionPatterns = mapOf(
            "live" to """\blive\b|现场|演唱会|音乐会|ライブ""",
            "inst" to """伴奏|\binst\b|instrumental|karaoke|off\s*vocal|オフボーカル|纯音乐版|消音""",
            "remix" to """remix|\brmx\b|\bmix\b""",
            "dj" to """\bdj\b|dj版|慢摇""",
            "acoustic" to """acoustic|不插电|unplugged""",
            "piano" to """钢琴|piano""",
            "guitar" to """吉他|guitar""",
            "orchestra" to """交响|orchestra|symphon""",
            "female" to """女声|女生版|\bfemale\b""",
            "male" to """男声|男生版|\bmale\b""",
            "duet" to """合唱版|对唱版|duet""",
            "demo" to """\bdemo\b|小样""",
            "cover" to """\bcover\b|翻唱|翻自""",
            "faster" to """加速|sped\s*up|nightcore""",
            "slower" to """降速|减速|慢速|slowed""",
            "speed" to """倍速|\d(\.\d+)?\s*x\b""",
            "extended" to """extended|加长""",
            "edit" to """radio\s*edit|\bedit\b|剪辑版""",
            "short" to """tv\s*size|tv版|short\s*ver|片段""",
            "lang:yue" to """粤语""",
            "lang:zh" to """国语|普通话""",
            "lang:ja" to """日语版|日文版|japanese\s*ver""",
            "lang:en" to """英文版|英语版|english\s*ver""",
            "lang:ko" to """韩语版|韩文版|korean\s*ver""",
        ).mapValues { Regex(it.value) }
    }
}

internal enum class LyricConfidence { Manual, Metadata, Recording, Direct }

internal data class LyricMatch(
    val score: Double,
    val confidence: LyricConfidence,
    val durationDifference: Long? = null,
)

internal object LyricMatching {
    private val separator = Regex("""[/、,，;&＆]""")
    private val artistListSeparator = Regex("""\s+/\s+|[、，;；]""")
    private val isrcPattern = Regex("""[A-Z]{2}[A-Z0-9]{3}\d{7}""")

    fun artists(track: Track): List<TrackArtist> = track.artists.ifEmpty {
        artistListSeparator.split(track.artist).map(String::trim).filter { it.isNotEmpty() && it != "本地文件" &&
            it != "未知歌手" && !it.equals("unknown artist", true) }.map(::TrackArtist)
    }

    fun keywords(track: Track): List<String> {
        val artist = artists(track).firstOrNull()
        val title = LyricTitle(track.title)
        val names = listOfNotNull(artist?.name, artist?.name?.let(LyricTextIdentity::chineseArtist), artist?.aliases?.firstOrNull())
            .filter(String::isNotBlank).distinct()
        return (listOf(listOfNotNull(track.title, names.firstOrNull()).joinToString(" ")) +
            names.map { "${title.searchTitle} $it" } +
            track.aliases.take(2).map { listOfNotNull(LyricTitle(it).searchTitle, names.firstOrNull()).joinToString(" ") } +
            title.searchTitle).filter(String::isNotBlank).map { it.take(220) }.distinct().take(6)
    }

    fun titleMatches(track: Track, hit: Track): Boolean {
        val own = LyricTitle(track.title)
        val found = LyricTitle(hit.title)
        if (own.base.isEmpty() || found.base.isEmpty()) return false
        if (own.versions != found.versions && !(own.versions == setOf("live") && found.versions.isEmpty())) return false
        if (own.variantDetails.any { (version, names) ->
                found.variantDetails[version]?.none { it in names } == true
            }) return false
        return own.base == found.base || own.names(track.aliases).any { it in found.names(hit.aliases) }
    }

    fun match(
        track: Track, hit: Track, aliases: Map<Long, List<String>> = emptyMap(), instrumental: Boolean? = null,
    ): LyricMatch? {
        if (!titleMatches(track, hit)) return null
        val own = LyricTitle(track.title)
        val found = LyricTitle(hit.title)
        val sameBase = own.base == found.base
        val duration = if (track.duration > 0 && hit.duration > 0) abs(track.duration - hit.duration) else null
        if (duration != null && duration > (track.duration * .04).toLong().coerceIn(3_000, 12_000)) return null
        val missingLiveTag = own.versions != found.versions
        if (missingLiveTag && (duration == null || duration > 2_000)) return null
        val expectedIsrc = validIsrc(track.isrc)
        val hitIsrc = validIsrc(hit.isrc)
        if (expectedIsrc != null && hitIsrc != null && expectedIsrc != hitIsrc) return null
        val sameRecording = expectedIsrc != null && expectedIsrc == hitIsrc
        val expected = artists(track).map { person ->
            (listOf(person.name) + person.aliases + aliases[person.id].orEmpty()).map(LyricTextIdentity::artist)
                .filter(String::isNotEmpty).toSet()
        }.filter(Set<String>::isNotEmpty)
        val reported = artists(hit).flatMap { person ->
            (listOf(person.name) + person.aliases).flatMap { name ->
                val whole = LyricTextIdentity.artist(name)
                if (expected.any { whole in it }) listOf(whole) else separator.split(name).map(LyricTextIdentity::artist)
            }
        }.filter(String::isNotEmpty).toSet()
        val matched = expected.map { it.any(reported::contains) }
        val trackAlbum = LyricTitle(track.album).base
        val hitAlbum = LyricTitle(hit.album).base
        val bothAlbums = trackAlbum.isNotEmpty() && hitAlbum.isNotEmpty()
        val sameAlbum = bothAlbums && trackAlbum == hitAlbum
        var score = 40.0 + when {
            LyricTextIdentity.key(track.title) == LyricTextIdentity.key(hit.title) -> 4
            sameBase -> 0
            else -> -4
        }
        if (duration != null) score += (18 - duration / 500.0).coerceAtLeast(0.0)
        if (bothAlbums) score += if (sameAlbum) 12 else -6
        if (missingLiveTag) score -= 6
        if (sameRecording) return LyricMatch(maxOf(102.0, score + 36), LyricConfidence.Recording, duration)

        if (matched.firstOrNull() != true) {
            // As upstream, accept an alternate credited instrumental only
            // when its base title and duration corroborate the recording.
            if (sameBase && duration != null && duration <= 2_000 && instrumental != false &&
                (expected.isNotEmpty() || sameAlbum)) return LyricMatch(score - 15, LyricConfidence.Metadata, duration)
            return null
        }
        if (duration == null && !sameAlbum && !sameBase) return null
        val extras = reported.count { name -> expected.none { name in it } }
        val agreement = matched.count { it }
        if (expected.size > 1 && agreement == 1 && extras > 0 && !sameAlbum) return null
        score += 30.0 * agreement / expected.size - minOf(8, extras * 4)
        val reliable = !missingLiveTag && duration != null && duration <= 3_000 &&
            (sameAlbum || (sameBase && agreement == expected.size && extras == 0))
        return LyricMatch(minOf(score, 104.0), if (reliable) LyricConfidence.Recording else LyricConfidence.Metadata, duration)
    }

    private fun validIsrc(raw: String?): String? =
        raw?.uppercase(Locale.ROOT)?.filter(Char::isLetterOrDigit)?.takeIf(isrcPattern::matches)
}

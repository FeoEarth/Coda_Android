package org.feoearth.coda

/**
 * Search rows can disappear while their queue is playing. Keep only catalog
 * identities here. Session cookies, URLs and grants are resolved at playback time.
 */
internal class PlaybackVersionIndex(private val capacity: Int = 256) {
    private data class Entry(val tracks: List<Track>, val aggregate: Boolean)
    private val variants = LinkedHashMap<String, Entry>(32, .75f, true)

    @Synchronized
    fun remember(original: Track, candidates: List<Track>, aggregate: Boolean = false) {
        if (!original.canMatchPlaybackSource()) return
        val known = variants[original.id]
        val versions = (candidates + known?.tracks.orEmpty()).filter { PlaybackIdentity.matches(original, it) }
            .distinctBy { it.playbackProvider }.take(MusicProvider.entries.size)
        if (versions.isEmpty()) return
        variants[original.id] = Entry(versions, aggregate || known?.aggregate == true)
        while (variants.size > capacity) variants.remove(variants.keys.first())
    }

    @Synchronized
    fun version(original: Track, provider: MusicProvider): Track? =
        variants[original.id]?.tracks?.firstOrNull { it.playbackProvider == provider && PlaybackIdentity.matches(original, it) }

    @Synchronized
    fun aggregateTracks(original: Track): List<Track> =
        variants[original.id]?.takeIf(Entry::aggregate)?.tracks.orEmpty().filter { PlaybackIdentity.matches(original, it) }
}

internal val playbackVersions = PlaybackVersionIndex()

internal object PlaybackIdentity {
    fun matches(original: Track, candidate: Track): Boolean {
        if (!original.canMatchPlaybackSource() || !candidate.canMatchPlaybackSource() || original.id == candidate.id ||
            original.playbackProvider == candidate.playbackProvider) return false
        val reference = SearchIdentity.song(original) ?: return false
        return SearchIdentity.song(candidate)?.matches(reference) == true
    }

    fun queries(track: Track): List<String> = listOf(
        "${track.title} ${LyricMatching.artists(track).firstOrNull()?.name.orEmpty()}".trim(),
        LyricTitle(track.title).searchTitle,
    ).filter(String::isNotBlank).distinct()
}

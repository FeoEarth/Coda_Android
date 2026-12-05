package org.feoearth.coda

import android.os.Bundle
import androidx.core.os.BundleCompat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal const val AUTO_PREFER_AUDIO_SOURCE = "auto-prefer-audio-source"

internal data class PlaybackSourceOption(
    val title: String, val selection: PlaybackSelection, val facts: PlaybackResourceFacts? = null,
    val error: String? = null,
) {
    fun encode(): Bundle = Bundle().apply {
        putString("title", title)
        when (selection) {
            is PlaybackSelection.Platform -> {
                putString("platform", selection.provider.name)
                putString("source-tier", selection.quality?.wire)
            }
            is PlaybackSelection.Script -> putString("script", selection.id)
        }
        putString("error", error)
        facts?.let {
            putString("tier", it.quality?.quality?.wire)
            putInt("bitrate", it.quality?.bitrate ?: 0)
            putBoolean("estimated", it.quality?.estimated == true)
            putString("mime", it.mime)
            putLong("bytes", it.bytes ?: 0)
            putLong("response", it.responseMs ?: -1)
            putBoolean("preview", it.preview)
            putBoolean("local", it.local)
            putBoolean("cached", it.cached)
        }
    }

    companion object {
        fun decode(bundle: Bundle): PlaybackSourceOption? {
            val title = bundle.getString("title") ?: return null
            val selection = bundle.playbackSelection() ?: return null
            val tier = AudioQuality.parse(bundle.getString("tier"))
            val facts = if (bundle.containsKey("mime") || tier != null) PlaybackResourceFacts(
                (selection as? PlaybackSelection.Platform)?.provider,
                (selection as? PlaybackSelection.Script)?.id,
                tier?.let { DetectedQuality(it, bundle.getInt("bitrate").takeIf { rate -> rate > 0 }, bundle.getBoolean("estimated")) },
                bundle.getString("mime"), bundle.getLong("bytes").takeIf { it > 0 },
                bundle.getLong("response").takeIf { it >= 0 },
                preview = bundle.getBoolean("preview"), local = bundle.getBoolean("local"), cached = bundle.getBoolean("cached"),
            ) else null
            return PlaybackSourceOption(title, selection, facts, bundle.getString("error"))
        }

        fun decodeAll(bundle: Bundle): List<PlaybackSourceOption> =
            BundleCompat.getParcelableArrayList(bundle, "sources", Bundle::class.java).orEmpty().mapNotNull(::decode)
    }
}

internal fun Bundle.playbackSelection(): PlaybackSelection? {
    val platform = getString("platform")?.let { value -> MusicProvider.entries.firstOrNull { it.name == value } }
    if (platform != null) return PlaybackSelection.Platform(platform, AudioQuality.parse(getString("source-tier")))
    return getString("script")?.let(PlaybackSelection::Script)
}

internal fun audioRank(quality: AudioQuality?): Int =
    AudioQualityPolicy.highest.indexOf(quality).takeIf { it >= 0 }?.let { AudioQualityPolicy.highest.size - it } ?: 0

internal fun bestPlaybackSource(options: List<PlaybackSourceOption>): PlaybackSourceOption? =
    options.filter { it.error == null && audioRank(it.facts?.quality?.quality) > 0 }.maxWithOrNull(
        compareBy<PlaybackSourceOption> { audioRank(it.facts?.quality?.quality) }.thenBy { it.selection is PlaybackSelection.Platform },
    )

internal class PlaybackSourceOptions(private val routing: PlaybackRouting, private val scripts: LxSource,
    private val qishuiAudio: QishuiAudioCache,
) {
    suspend fun platforms(track: Track, order: List<MusicProvider>): List<PlaybackSourceOption> = coroutineScope {
        order.map { provider ->
            async {
                val selection = PlaybackSelection.Platform(provider)
                val result = racePlayback(listOf(provider), 0, 14_000, ::playbackFailureMessage) { routing.version(track, it) }
                PlaybackSourceOption(provider.label, selection, error = result.failures[provider])
            }
        }.awaitAll()
    }

    suspend fun inspect(track: Track, official: ResolvedPlayback?, preference: PlaybackPreference): List<PlaybackSourceOption> =
        coroutineScope {
            val platform = async { inspectOfficial(official) }
            val enabled = scripts.sources.value.filter(CustomAudioSource::enabled)
            val imported = enabled.map { script ->
                async {
                    val selection = PlaybackSelection.Script(script.id)
                    if (official == null) return@async PlaybackSourceOption(script.name, selection,
                        error = "需核验官方完整播放授权")
                    val result = racePlayback(listOf(script.id), 0, 16_000, ::playbackFailureMessage) {
                        routing.custom(track, official, it, preference)
                    }
                    PlaybackSourceOption(script.name, selection, result.choice?.second?.facts(), result.failures[script.id])
                }
            }.awaitAll()
            platform.await() + imported
        }

    private suspend fun inspectOfficial(official: ResolvedPlayback?): List<PlaybackSourceOption> {
        val stream = official ?: return emptyList()
        val provider = stream.origin.track.playbackProvider ?: return emptyList()
        val result = racePlayback(listOf(provider), 0, 14_000, ::playbackFailureMessage) {
            runInterruptible(Dispatchers.IO) {
                PlaybackStreams.options(stream.origin, scripts, qishuiAudio, PlaybackOutput.current)
            }
        }
        val current = stream.facts()
        val qualities = PlayerQuality.menuOptions(result.choice?.second.orEmpty(), current.quality)
        if (qualities.isEmpty()) return listOf(PlaybackSourceOption(provider.label, PlaybackSelection.Platform(provider),
            current, result.failures[provider] ?: "官方音源暂无可核验音质"))
        return qualities.map { quality ->
            val facts = if (quality.quality == current.quality?.quality) current.copy(quality = quality) else
                PlaybackResourceFacts(provider, null, quality, null, null, null)
            PlaybackSourceOption(quality.quality.label, PlaybackSelection.Platform(provider, quality.quality), facts)
        }
    }

    suspend fun prefer(track: Track, official: ResolvedPlayback, actual: AudioQuality): String? {
        val options = scripts.sources.value.filter(CustomAudioSource::enabled).map { it.id }
        val choice = racePlayback(options, 8_000, 18_000, ::playbackFailureMessage) {
            val result = routing.custom(track, official, it, PlaybackPreference(AudioQuality.Standard, highest = true))
            if (audioRank(result.audio.quality) <= audioRank(actual)) throw TrackUnavailable("此音源音质未高于当前播放")
            result
        }
        return choice.choice?.first
    }
}

internal object PlaybackFailures {
    private val entries = object : LinkedHashMap<String, String>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
    }

    @Synchronized fun set(id: String, failure: String) { entries[id] = failure }
    @Synchronized fun get(id: String): String? = entries[id]
    @Synchronized fun clear(id: String) { entries.remove(id) }
}

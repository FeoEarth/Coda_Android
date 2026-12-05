// SPDX-License-Identifier: AGPL-3.0-or-later
// Labels and quality selection follow Coda v0.1.4's NowPlayingQualityControl.
package org.feoearth.coda

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

internal data class PlaybackOrigin(
    val track: Track, val attempt: PlaybackAttempt = PlaybackAttempt.Official, val local: Boolean = false,
    val scriptId: String? = null,
) {
    val external get() = attempt == PlaybackAttempt.Custom || attempt.provider != null
}

internal data class PlaybackPreference(val quality: AudioQuality, val highest: Boolean)

internal data class ResolvedPlayback(
    val origin: PlaybackOrigin, val audio: OfficialAudio, val referer: String? = null, val cacheKey: String? = null,
    val accepted: List<AudioQuality>? = null, val account: String? = null,
    val preference: PlaybackPreference? = null,
    val accountRevision: PlaybackAccount? = null,
    val previousFailures: Map<String, String> = emptyMap(),
    val offline: Boolean = false,
)

internal data class PlaybackQualityState(
    val item: String? = null,
    val trackId: String? = null,
    val origin: PlaybackOrigin? = null,
    val served: DetectedQuality? = null,
    val badge: DetectedQuality? = null,
    val switching: Boolean = false,
    val resource: PlaybackResourceFacts? = null,
    val sourceFailure: String? = null,
) {
    fun loading(item: String?, trackId: String?) = if (trackId == null) PlaybackQualityState()
        else PlaybackQualityState(item, trackId, badge = badge)

    fun resolved(origin: PlaybackOrigin, option: DetectedQuality?) = copy(
        origin = origin, served = option, badge = option,
    )
}

internal object PlayerQuality {
    val state = MutableStateFlow(PlaybackQualityState())
    val updates = state.asStateFlow()

    fun label(option: DetectedQuality): String {
        val title = option.quality.label
        val bitrate = option.bitrate?.takeIf { it > 0 } ?: return title
        val rate = String.format(Locale.ROOT, "%.1f", bitrate / 1000.0).removeSuffix(".0")
        return "$title · " + (if (option.estimated) "约" else "") + "$rate kbps"
    }

    fun menuOptions(available: List<DetectedQuality>, served: DetectedQuality?): List<DetectedQuality> {
        val items = available.associateBy(DetectedQuality::quality).toMutableMap()
        if (served != null) {
            if (served.bitrate != null || served.quality !in items) items[served.quality] = served
        }
        if (AudioQuality.Extra in items) items.remove(AudioQuality.Higher)
        return items.values.sortedBy { AudioQualityPolicy.settings.indexOf(it.quality.preferenceGroup) }
    }
}

internal val AudioQuality.showsPlaybackWave: Boolean get() = isSpecial || this == AudioQuality.HiRes || this == AudioQuality.Lossless

internal fun bitrateBps(raw: Long?): Int? = raw?.takeIf { it > 0 }?.let {
    (if (it < 1_000) it * 1_000 else it).takeIf { rate -> rate <= Int.MAX_VALUE }?.toInt()
}

internal fun estimatedBitrate(bytes: Long?, duration: Long): Int? = if (bytes != null && bytes > 0 && duration > 0) {
    (bytes.toDouble() * 8_000 / duration).takeIf { it in 1.0..Int.MAX_VALUE.toDouble() }?.toInt()
} else null

internal fun decodedQuality(
    advertised: OfficialAudio?, mime: String?, sampleRate: Int, bitDepth: Int, bitrate: Int, duration: Long, channels: Int = 0,
): DetectedQuality? {
    val verified = advertised?.takeIf { it.verified }
    val specification = verified?.specification
    val reported = verified?.bitrate?.takeIf { it > 0 }
    val formatRate = bitrate.takeIf { it > 0 }
    val estimated = estimatedBitrate(advertised?.bytes, duration)
    val rate = formatRate ?: reported ?: estimated
    val lossless = mime in setOf("audio/flac", "audio/alac", "audio/raw", "audio/x-wav", "audio/wav", "audio/x-aiff")
    val special = verified?.quality?.takeIf {
        it.isSpecial && specification != null && when (it) {
            AudioQuality.Master -> lossless && specification.lossless
            AudioQuality.Spatial -> specification.mime == mime &&
                (channels <= 0 || channels == specification.channels)
            else -> specification.mime == mime || lossless && specification.lossless
        }
    }
    val tier = when {
        special != null -> special
        lossless -> {
            val depth = if (bitDepth > 0) bitDepth else specification?.bitsPerSample ?: 0
            if (sampleRate > 48_000 || depth > 16) AudioQuality.HiRes else AudioQuality.Lossless
        }
        mime in setOf("audio/mpeg", "audio/mp4a-latm", "audio/aac", "audio/opus", "audio/vorbis", "audio/ac3", "audio/eac3", "audio/eac3-joc") ->
            rate?.let(AudioHeader::lossyTier)
        else -> specification?.takeIf { it.mime == mime }?.tier(rate)
    } ?: return null
    return DetectedQuality(tier, rate, formatRate == null && (reported == null && estimated != null || advertised?.estimatedBitrate == true))
}

internal data class PlaybackResourceFacts(
    val platform: MusicProvider?,
    val scriptId: String?,
    val quality: DetectedQuality?,
    val mime: String?,
    val bytes: Long?,
    val responseMs: Long?,
    val preview: Boolean = false,
    val local: Boolean = false,
    val cached: Boolean = false,
)

internal fun ResolvedPlayback.facts(detected: DetectedQuality? = null): PlaybackResourceFacts =
    PlaybackResourceFacts(origin.track.playbackProvider, origin.scriptId, detected ?: audio.quality?.let {
        DetectedQuality(it, audio.bitrate, audio.estimatedBitrate)
    }, audio.specification?.mime, audio.bytes, audio.responseMs, audio.preview, origin.local, offline && cacheKey != null)

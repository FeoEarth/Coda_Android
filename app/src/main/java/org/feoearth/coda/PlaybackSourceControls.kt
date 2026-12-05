// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import android.content.SharedPreferences
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal class PlaybackSourceControls(
    private val preferences: SharedPreferences, private val scope: CoroutineScope,
    private val scripts: LxSource, private val qishuiAudio: QishuiAudioCache, private val controller: () -> MediaController?,
) {
    private val auto = MutableStateFlow(preferences.getBoolean(AUTO_PREFER_AUDIO_SOURCE, false))
    val automatic = auto.asStateFlow()
    private val crossPlatform = MutableStateFlow(preferences.getBoolean("alternate-streams", true))
    val alternates = crossPlatform.asStateFlow()

    internal data class QualityQuery(val track: Track, val origin: PlaybackOrigin,
        val account: PlaybackAccount, val output: AudioOutputCapabilities)
    internal data class QualityOptions(val request: QualityQuery? = null, val available: List<DetectedQuality>? = null,
        val failed: Boolean = false)
    private val qualities = MutableStateFlow(QualityOptions())
    val qualityOptions = qualities.asStateFlow()
    private var qualityLookup: Job? = null

    fun query(track: Track, origin: PlaybackOrigin, output: AudioOutputCapabilities) =
        QualityQuery(track, origin, PlaybackStreams.accountRevision(origin.track.playbackProvider), output)

    fun loadQualities(request: QualityQuery, reload: Boolean = false) {
        if (!reload && qualities.value.request == request) return
        qualityLookup?.cancel()
        qualities.value = QualityOptions(request)
        qualityLookup = scope.launch {
            val result = try {
                QualityOptions(request, runInterruptible(Dispatchers.IO) {
                    PlaybackStreams.options(request.origin, scripts, qishuiAudio, request.output)
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                QualityOptions(request, emptyList(), failed = true)
            }
            if (qualities.value.request == request && query(request.track, request.origin, request.output) == request) qualities.value = result
        }
    }

    fun resetQualities() {
        qualityLookup?.cancel()
        qualities.value = QualityOptions()
    }

    fun setAlternates(enabled: Boolean) {
        preferences.edit().putBoolean("alternate-streams", enabled).apply()
        crossPlatform.value = enabled
    }

    fun setAutomatic(enabled: Boolean) {
        preferences.edit().putBoolean(AUTO_PREFER_AUDIO_SOURCE, enabled).apply()
        auto.value = enabled
    }

    suspend fun options(track: Track, platforms: Boolean): List<PlaybackSourceOption>? =
        command(track, PROBE_PLAYBACK_SOURCES) { putBoolean("platforms", platforms) }
            ?.takeIf { it.containsKey("sources") }?.let(PlaybackSourceOption::decodeAll)

    suspend fun switch(track: Track, selection: PlaybackSelection, preference: PlaybackPreference): String? =
        command(track, SWITCH_PLAYBACK_SOURCE) {
            when (selection) {
                is PlaybackSelection.Platform -> {
                    putString("platform", selection.provider.name)
                    putString("source-tier", selection.quality?.wire)
                }
                is PlaybackSelection.Script -> putString("script", selection.id)
            }
            putString("quality", preference.quality.wire)
            putBoolean("highest", preference.highest)
        }?.getString("notice")

    private suspend fun command(track: Track, action: String, arguments: Bundle.() -> Unit): Bundle? {
        val player = controller() ?: return null
        val item = player.currentMediaItem ?: return null
        if (item.mediaId != track.id) return null
        val id = item.playbackResourceId() ?: return null
        val future = player.sendCustomCommand(SessionCommand(action, Bundle.EMPTY),
            Bundle().apply { putString("item", id); arguments() })
        return suspendCancellableCoroutine { continuation ->
            future.addListener({
                continuation.resume(runCatching { future.get().extras }.getOrNull())
            }, Runnable::run)
            continuation.invokeOnCancellation { future.cancel(false) }
        }
    }
}

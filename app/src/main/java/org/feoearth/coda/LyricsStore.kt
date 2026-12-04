// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.IOException

internal enum class LyricStatus { Idle, Loading, Ready, NoLyrics, Instrumental, Failed }

internal data class LyricsState(
    val trackId: String? = null,
    val choice: LyricChoice = LyricChoice(),
    val status: LyricStatus = LyricStatus.Idle,
    val selection: LyricSelection? = null,
    val message: String? = null,
) {
    val document get() = selection?.document
    val resolved get() = status !in setOf(LyricStatus.Idle, LyricStatus.Loading)
    val subtitle get() = selection?.let {
        listOfNotNull(it.source.label, it.document.type, "含推算时间".takeIf { _ -> it.document.hasInferredTiming }).joinToString(" · ")
    } ?: choice.source.label
}

internal interface LyricPreferences {
    var localNetwork: Boolean
    var folder: String?
    fun choice(trackId: String): LyricChoice
    fun save(trackId: String, choice: LyricChoice)
}

internal class AndroidLyricPreferences(private val preferences: SharedPreferences) : LyricPreferences {
    override var localNetwork: Boolean
        get() = preferences.getBoolean("lyric-local-online", false)
        set(value) { preferences.edit().putBoolean("lyric-local-online", value).apply() }
    override var folder: String?
        get() = preferences.getString("lyric-sidecar-folder", null)
        set(value) { preferences.edit().putString("lyric-sidecar-folder", value).apply() }

    override fun choice(trackId: String): LyricChoice {
        val source = preferences.getString("lyric-source:$trackId", null)?.let { raw ->
            LyricSource.entries.firstOrNull { it.name == raw }
        } ?: LyricSource.Automatic
        val match = if (source in LyricSource.online) preferences.getString("lyric-match:$trackId", null)
            ?.let { runCatching { Track.fromJson(JSONObject(it)) }.getOrNull() } else null
        return LyricChoice(source, match)
    }

    override fun save(trackId: String, choice: LyricChoice) {
        preferences.edit().putString("lyric-source:$trackId", choice.source.name.takeUnless { choice.source == LyricSource.Automatic })
            .putString("lyric-match:$trackId", choice.recording?.lyricReference()?.toJson()?.toString()).apply()
    }
}

/** The MediaController's track, not a composable, owns the lyric request lifetime. */
internal class LyricsStore(
    private val scope: CoroutineScope,
    private val resolver: LyricResolver,
    private val preferences: LyricPreferences,
) {
    var state by mutableStateOf(LyricsState())
        private set
    var localNetwork by mutableStateOf(preferences.localNetwork)
        private set
    var folder by mutableStateOf(preferences.folder)
        private set

    private var current: Track? = null
    private var currentRequest: LyricRequest? = null
    private var job: Job? = null
    private var revision = 0L

    fun forTrack(track: Track?): LyricsState {
        val value = state
        return if (track?.id == value.trackId) value else LyricsState(trackId = track?.id)
    }

    fun setTrack(track: Track?) {
        current = track
        if (track == null) {
            revision++
            job?.cancel()
            currentRequest = null
            state = LyricsState()
        } else request(track, refresh = false)
    }

    fun select(track: Track, source: LyricSource, recording: Track? = null) {
        val choice = LyricChoice(source, recording?.lyricReference())
        preferences.save(track.id, choice)
        current?.takeIf { it.id == track.id }?.let { request(it, refresh = false) }
    }

    fun networkReconnected() {
        if (state.status == LyricStatus.Failed && currentRequest?.onlineAllowed == true && job?.isActive != true) {
            current?.let { request(it, refresh = true) }
        }
    }

    fun refresh(track: Track) {
        current?.takeIf { it.id == track.id }?.let { request(it, refresh = true) }
    }

    fun changeLocalNetwork(enabled: Boolean) {
        if (localNetwork == enabled) return
        localNetwork = enabled
        preferences.localNetwork = enabled
        val track = current?.takeIf { it.localUri != null } ?: return
        if (preferences.choice(track.id).source == LyricSource.Automatic) request(track, refresh = enabled)
    }

    fun changeFolder(uri: Uri?) {
        val value = uri?.toString()
        if (folder == value) return
        folder = value
        preferences.folder = value
        current?.takeIf { it.localUri != null }?.let { request(it, refresh = true) }
    }

    suspend fun search(track: Track, source: LyricSource, query: String): List<LyricHit> =
        if (source !in LyricSource.online || query.isBlank()) emptyList()
        else resolver.manualSearch(track, source, query)

    private fun request(track: Track, refresh: Boolean) {
        val choice = preferences.choice(track.id)
        val next = LyricRequest(track, choice, localNetwork && track.localUri != null, folder.takeIf { track.localUri != null })
        if (!refresh && currentRequest?.cacheKey == next.cacheKey && currentRequest?.onlineAllowed == next.onlineAllowed) return
        val expected = ++revision
        job?.cancel()
        currentRequest = next
        // Retain the current document during a same-song reload, including
        // source selection. If that source is unavailable, report the error
        // with the actual source still shown in the menu.
        state = LyricsState(track.id, choice, LyricStatus.Loading, state.selection.takeIf { state.trackId == track.id })
        job = scope.launch {
            var remainingRetries = if (choice.source == LyricSource.Automatic && next.onlineAllowed) 1 else 0
            var result: LyricResolution
            var force = refresh
            do {
                result = try {
                    resolver.resolve(next, force) { interim ->
                        if (expected == revision) state = state.copy(selection = interim)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    LyricResolution(failed = true)
                }
                currentCoroutineContext().ensureActive()
                if (expected != revision) return@launch
                if (!result.failed || result.selection != null || remainingRetries == 0) break
                remainingRetries--
                force = true
                delay(2_000)
            } while (true)
            val actual = result.selection ?: state.selection
            val status = when {
                result.failed -> LyricStatus.Failed
                result.selection == null -> LyricStatus.NoLyrics
                actual?.document?.instrumental == true -> LyricStatus.Instrumental
                else -> LyricStatus.Ready
            }
            val message = when {
                result.failed -> "歌词加载失败"
                result.selection == null && choice.source != LyricSource.Automatic -> "${choice.source.label}未找到匹配的歌词"
                else -> null
            }
            state = state.copy(status = status, selection = actual, message = message)
        }
    }
}

internal class LyricFileActions(
    private val scope: CoroutineScope,
    private val files: LocalLyrics,
    private val cache: LyricCache,
    private val store: LyricsStore,
) {
    suspend fun hasImport(track: Track): Boolean = runInterruptible(Dispatchers.IO) { cache.imported(track.id) != null }

    fun import(track: Track, uri: Uri?, report: (String) -> Unit) {
        if (uri == null) return
        scope.launch {
            try {
                runInterruptible(Dispatchers.IO) {
                    runCatching { files.grantRead(uri) }
                    val document = files.readFile(uri, track.duration)
                    if (!document.hasContent) throw IOException("文件中没有可读取的歌词")
                    cache.keepImport(track.id, document)
                }
                store.select(track, LyricSource.Imported)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report("无法导入歌词，请检查文件格式和读取权限")
            }
        }
    }

    fun authorize(uri: Uri?, report: (String) -> Unit) {
        if (uri == null) return
        scope.launch {
            try {
                runInterruptible(Dispatchers.IO) { files.grantRead(uri) }
                store.changeFolder(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report("无法保存歌词目录的读取权限")
            }
        }
    }
}

internal class LyricConnectivity(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var observer: ConnectivityManager.NetworkCallback? = null

    fun connected() = manager == null || runCatching { manager.activeNetwork != null }.getOrDefault(true)

    fun observe(scope: CoroutineScope, store: LyricsStore) {
        if (observer != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { store.networkReconnected() }
            }
        }
        if (manager != null && runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess) observer = callback
    }

    fun close() {
        observer?.let { callback -> runCatching { manager?.unregisterNetworkCallback(callback) } }
        observer = null
    }
}

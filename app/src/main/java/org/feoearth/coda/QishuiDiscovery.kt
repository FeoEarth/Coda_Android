// SPDX-License-Identifier: AGPL-3.0-or-later
// Feed state and request fields follow Coda v0.1.5 QishuiListeningScenes.swift.
package org.feoearth.coda

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal data class QishuiScene(val title: String, val mode: String, val id: Int? = null) {
    companion object {
        val default = QishuiScene("默认推荐", "default")
        val preferences = listOf(default, QishuiScene("熟悉模式", "familiar"), QishuiScene("新鲜模式", "fresh"))
    }
}

data class QishuiRadio(val id: String, val flow: Int, val trigger: String) : java.io.Serializable {
    private companion object { const val serialVersionUID = 1L }
}

internal sealed interface QishuiFeed {
    data class Scene(val value: QishuiScene) : QishuiFeed
    data class Radio(val value: QishuiRadio) : QishuiFeed
}

internal data class QishuiFeedState(
    val kind: QishuiFeed, val startedAt: Long, val count: Int = 0, val cursor: String = "", val more: Boolean = true,
)

internal data class QishuiFeedPage(val tracks: List<Track>, val state: QishuiFeedState)
internal data class QishuiDiscoveryPage(val entries: List<CatalogEntry>, val exposure: List<Long>, val more: Boolean)

internal data class QishuiPlayed(val id: String, val position: Long, val duration: Long) {
    fun json(): JSONObject = JSONObject().put("type", "track").put("media_id", id)
        .put("played_mills", position).put("duration", duration / 1000)
}

internal object QishuiDiscovery {
    fun mixed(channel: Int, exposure: List<Long>): QishuiDiscoveryPage {
        val body = Qishui.officialRequest("/luna/pc/discover/mix", mapOf("region" to "cn"),
            payload = JSONObject().put("block_type", "discover_playlist_mix").put("sub_channel_id", channel)
                .put("exposure_radio_list", JSONArray(exposure)))
        val blocks = body.optJSONArray("inner_block")?.objects() ?: throw IOException("汽水发现页未返回内容")
        val resources = blocks.flatMap { listOf(it) + it.optJSONArray("resources").objects() }
        val entries = resources.mapNotNull { resource ->
            if (channel == -2) radio(resource)
            else resource.optJSONObject("entity")?.optJSONObject("playlist")?.let { Qishui.playlistEntry(it) }
        }.distinctBy(CatalogEntry::id)
        val ids = blocks.mapNotNull { it.string("inner_block_id")?.toLongOrNull()?.takeIf { id -> id > 0 } }
        return QishuiDiscoveryPage(entries, ids, body.qishuiFlag("has_more"))
    }

    fun scenes(session: Map<String, String>): List<QishuiScene> = parseScenes(QishuiSigner.client.request(
        "/luna/pc/feed/mode", payload = JSONObject(), account = session,
    ))

    internal fun parseScenes(body: JSONObject): List<QishuiScene> {
        val blocks = body.optJSONArray("feed_mode_block")?.objects() ?: throw IOException("汽水听歌场景响应不完整")
        return (QishuiScene.preferences + blocks.flatMap { it.optJSONArray("feed_mode").objects() }.mapNotNull {
            val scene = it.optJSONObject("entity")?.optJSONObject("feed_scene_mode") ?: return@mapNotNull null
            val mode = scene.string("sub_queue_type") ?: return@mapNotNull null
            val name = it.string("text") ?: return@mapNotNull null
            val id = scene.optInt("scene_mode_id", -1).takeIf { value -> value >= 0 } ?: return@mapNotNull null
            QishuiScene(name, mode, id)
        }).distinctBy(QishuiScene::mode)
    }

    internal fun feedRequest(state: QishuiFeedState, played: List<QishuiPlayed>): Pair<String, JSONObject> {
        val payload = JSONObject().put("played_media", JSONArray(played.take(20).map(QishuiPlayed::json)))
        val first = state.count == 0
        val path = when (val kind = state.kind) {
            is QishuiFeed.Scene -> {
                payload.put("did_first_use_time", state.startedAt).put("is_first_request", first).put("is_did_first_request", first)
                    .put("feed_counts", JSONObject().put("mix_session_count", state.count + 1))
                val scene = kind.value
                val preferences = when {
                    scene.id != null -> JSONObject().put("scene_mode_id", scene.id)
                    scene != QishuiScene.default -> JSONObject().put("preference_mode", scene.mode)
                    else -> null
                }
                if (preferences != null) payload.put("feed_preference", preferences)
                "/luna/pc/feed/song-tab"
            }
            is QishuiFeed.Radio -> {
                payload.put("radio_id", kind.value.id).put("cursor", state.cursor)
                    .put("flow_type", kind.value.flow).put("trigger_info", kind.value.trigger)
                "/luna/pc/feed/radio/tracks"
            }
        }
        return path to payload
    }

    fun feed(session: Map<String, String>, state: QishuiFeedState, played: List<QishuiPlayed>, excluded: Set<String>): QishuiFeedPage {
        var next = state
        repeat(3) {
            if (!next.more) return QishuiFeedPage(emptyList(), next)
            checkAudioRequest()
            val (path, payload) = feedRequest(next, played)
            val response = QishuiSigner.client.request(path, payload = payload, account = session)
            val items = response.optJSONArray("items")?.objects() ?: throw IOException("汽水推荐未返回歌曲")
            val cursor = response.string("next_cursor", "cursor").orEmpty()
            val more = !response.has("has_more") || response.qishuiFlag("has_more")
            next = next.copy(count = next.count + 1, cursor = cursor,
                more = more && (next.kind !is QishuiFeed.Radio || cursor.isNotEmpty() && cursor != next.cursor))
            val songs = items.mapNotNull(Qishui::resourceSong).distinctBy(Track::id).filterNot { it.id in excluded }
            if (songs.isNotEmpty()) return QishuiFeedPage(songs, next)
        }
        return QishuiFeedPage(emptyList(), next)
    }

    private fun radio(item: JSONObject): CatalogEntry? {
        if (item.string("type") != "radio") return null
        val style = item.optJSONObject("style") ?: return null
        val link = style.string("link")?.substringAfter('?')?.let { "https://qishui.com/?$it".toHttpUrlOrNull() }
        val id = item.string("resource_id") ?: link?.queryParameter("queue_id") ?: return null
        val number = id.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val title = style.string("title") ?: return null
        val art = Qishui.image(style.optJSONArray("cover_url_list")?.opt(0))
        return CatalogEntry(number, title, "", art, CatalogKind.Playlists, MusicProvider.Qishui, remoteKey = id,
            isRadio = true, qishuiRadio = QishuiRadio(id, link?.queryParameter("flow_type")?.toIntOrNull() ?: 2,
                link?.queryParameter("trigger_info").orEmpty()))
    }
}

internal class QishuiDiscoveryStore(private val scope: CoroutineScope, private val prefs: SharedPreferences) {
    var playlists by mutableStateOf(DiscoveryState())
        private set
    var radios by mutableStateOf(DiscoveryState())
        private set
    var scenes by mutableStateOf(QishuiScene.preferences)
        private set
    var sceneError by mutableStateOf<String?>(null)
        private set
    var sceneLoading by mutableStateOf(false)
        private set
    private var playlistRequest: Job? = null
    private var radioRequest: Job? = null
    private var sceneRequest: Job? = null
    private var lastAccount: String? = null
    private var exposures = emptyList<Long>()
    var more by mutableStateOf(false)
        private set

    fun loadPublic(refresh: Boolean = false) {
        if (refresh || playlists.entries.isEmpty()) loadPlaylists(replace = true)
        if (radioRequest?.isActive == true || !refresh && radios.entries.isNotEmpty()) return
        radios = radios.copy(error = null, loading = true)
        radioRequest = scope.launch {
            try {
                radios = DiscoveryState(entries = runInterruptible(Dispatchers.IO) { QishuiDiscovery.mixed(-2, emptyList()).entries })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                radios = radios.copy(loading = false, error = "汽水电台加载失败")
            }
        }
    }

    fun loadPlaylists(replace: Boolean = false) {
        if (playlistRequest?.isActive == true || !replace && !more) return
        playlists = playlists.copy(loading = true, error = null)
        val sent = if (replace) emptyList() else exposures
        playlistRequest = scope.launch {
            try {
                val page = runInterruptible(Dispatchers.IO) { QishuiDiscovery.mixed(0, sent) }
                exposures = (sent + page.exposure).distinct().takeLast(400)
                more = page.more && page.exposure.any { it !in sent }
                val prior = if (replace) emptyList() else playlists.entries
                playlists = DiscoveryState(entries = (prior + page.entries).distinctBy(CatalogEntry::id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                playlists = playlists.copy(loading = false, error = "汽水推荐歌单加载失败")
            }
        }
    }

    fun resetAccount() {
        lastAccount = null
        sceneRequest?.cancel()
        sceneRequest = null
        scenes = QishuiScene.preferences
        sceneError = null
        sceneLoading = false
    }

    fun loadScenes(refresh: Boolean = false) {
        val session = Qishui.credentials
        val account = session["userid"] ?: return
        if (sceneRequest?.isActive == true || !refresh && lastAccount == account) return
        val key = "qishui-scenes.$account"
        val cached = runCatching { JSONArray(prefs.getString(key, "[]").orEmpty()).objects() }.getOrDefault(emptyList())
        if (cached.isNotEmpty()) scenes = QishuiScene.preferences + cached.mapNotNull {
            val title = it.string("title") ?: return@mapNotNull null
            val mode = it.string("mode") ?: return@mapNotNull null
            QishuiScene(title, mode, it.optInt("id", -1).takeIf { id -> id >= 0 })
        }
        sceneLoading = true
        sceneError = null
        sceneRequest = scope.launch {
            try {
                val result = runInterruptible(Dispatchers.IO) { QishuiDiscovery.scenes(session) }
                if (!Qishui.hasSameSession(session)) return@launch
                lastAccount = account
                scenes = result
                val serialized = JSONArray(result.filter { it.id != null }.map {
                    JSONObject().put("title", it.title).put("mode", it.mode).put("id", it.id)
                })
                prefs.edit().putString(key, serialized.toString()).apply()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (Qishui.hasSameSession(session)) sceneError = if (error is SignerConsentRequired || error is QishuiSessionExpired)
                    error.localizedMessage else "汽水听歌场景加载失败"
            } finally {
                if (Qishui.hasSameSession(session)) sceneLoading = false
            }
        }
    }
}

internal class QishuiQueueContinuation(private val scope: CoroutineScope) {
    var starting by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private data class Active(val session: Map<String, String>, val state: QishuiFeedState)
    private var active: Active? = null
    private var loading: Job? = null
    private var selection: Job? = null
    private var nextRequest = 0L
    private val played = linkedMapOf<String, QishuiPlayed>()

    fun reset() {
        active = null
        loading?.cancel()
        selection?.cancel()
        selection = null
        loading = null
        played.clear()
        nextRequest = 0
        starting = false
        error = null
    }

    fun start(kind: QishuiFeed, play: (List<Track>) -> Unit) {
        selection?.cancel()
        val session = Qishui.credentials.takeIf { it["userid"] != null } ?: return
        starting = true
        error = null
        val state = QishuiFeedState(kind, System.currentTimeMillis() / 1000)
        selection = scope.launch {
            try {
                val page = runInterruptible(Dispatchers.IO) { QishuiDiscovery.feed(session, state, emptyList(), emptySet()) }
                if (!Qishui.hasSameSession(session)) return@launch
                if (page.tracks.isEmpty()) throw TrackUnavailable("汽水暂时没有推荐歌曲")
                selection = null
                play(page.tracks)
                active = Active(session, page.state)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (session == Qishui.credentials) error = message(failure)
            } finally {
                if (session == Qishui.credentials) starting = false
            }
        }
    }

    val isActive get() = active != null

    fun record(track: Track?, position: Long) {
        if (active == null || track?.playbackProvider != MusicProvider.Qishui || track.duration <= 0 || position <= 0) return
        val id = track.id.substringAfter(':')
        played.remove(id)
        played[id] = QishuiPlayed(id, position.coerceAtMost(track.duration), track.duration)
        if (played.size > 20) played.remove(played.keys.first())
    }

    fun update(player: Player, track: Track?, queue: List<Track>) {
        val current = active ?: return
        if (!Qishui.hasSameSession(current.session)) { reset(); return }
        record(track, player.currentPosition)
        if (!current.state.more || loading?.isActive == true || System.currentTimeMillis() < nextRequest ||
            player.mediaItemCount - player.currentMediaItemIndex > 2) return
        val excluded = queue.mapTo(mutableSetOf(), Track::id)
        val history = played.values.toList().asReversed()
        loading = scope.launch {
            try {
                val page = runInterruptible(Dispatchers.IO) { QishuiDiscovery.feed(current.session, current.state, history, excluded) }
                if (active != current || !Qishui.hasSameSession(current.session)) return@launch
                active = current.copy(state = page.state)
                nextRequest = System.currentTimeMillis() + if (page.tracks.isEmpty()) 5_000 else 1_000
                if (page.tracks.isNotEmpty()) {
                    val tail = player.mediaItemCount
                    player.addMediaItems(page.tracks.map(Track::mediaItem))
                    if (player.playbackState == Player.STATE_ENDED) {
                        player.seekToDefaultPosition(tail)
                        player.prepare()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (active == current) {
                    nextRequest = System.currentTimeMillis() + 10_000
                    error = message(failure)
                }
            }
        }
    }

    private fun message(error: Exception) = when (error) {
        is SignerConsentRequired, is QishuiSessionExpired, is TrackUnavailable -> error.localizedMessage.orEmpty()
        else -> "汽水音乐暂时无法载入下一批推荐"
    }
}

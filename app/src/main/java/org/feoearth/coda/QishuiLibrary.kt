// SPDX-License-Identifier: AGPL-3.0-or-later
// Wire formats follow Coda v0.1.5 and libresoda playlist_edit.rs.
package org.feoearth.coda

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal class QishuiLibrary(private val session: Map<String, String>) {
    fun create(name: String, isPrivate: Boolean): CatalogEntry {
        val title = validatedName(name)
        val body = post("playlist", JSONObject().put("name", title).put("is_private", isPrivate))
        val data = body.optJSONObject("data")
        val fields = data?.optJSONObject("playlist") ?: body.optJSONObject("playlist") ?: JSONObject()
        val id = listOf(fields.string("id"), data?.string("playlist_id", "id"), body.string("playlist_id"))
            .firstOrNull { it?.toLongOrNull()?.let { value -> value > 0 } == true } ?: throw invalid()
        fields.put("id", id)
        if (fields.string("public_title", "title", "name") == null) fields.put("name", title)
        return Qishui.playlistEntry(fields, session["userid"])?.copy(owned = true) ?: throw invalid()
    }

    fun rename(entry: CatalogEntry, name: String) = write("playlist/update",
        JSONObject().put("playlist_id", id(entry)).put("name", validatedName(name)))

    fun delete(entry: CatalogEntry) = write("playlist/delete", JSONObject().put("playlist_ids", JSONArray(listOf(id(entry)))))

    fun changeSongs(entry: CatalogEntry, track: Track, add: Boolean) = write(
        if (add) "playlist/media/append" else "playlist/media/delete",
        JSONObject().put("playlist_id", id(entry)).put("media", media(track)),
    )

    fun setLiked(track: Track, liked: Boolean) = write(if (liked) "collection/media" else "collection/media/delete",
        JSONObject().put("media", media(track)).apply { if (liked) put("scene", "") })

    fun setSaved(entry: CatalogEntry, saved: Boolean) {
        val key = collectionKey(entry.kind)
        write("collection/$key" + if (saved) "" else "/delete", JSONObject().put("${key}_ids", JSONArray(listOf(id(entry)))))
    }

    fun collections(kind: CatalogKind): List<CatalogEntry> {
        val key = collectionKey(kind)
        val path = if (kind == CatalogKind.Artists) "/luna/me/collection/artist" else "/luna/me/collection/mixed"
        return paginate(kind) { cursor ->
            Qishui.officialRequest(path, mapOf("cursor" to cursor, "count" to "100") +
                if (kind == CatalogKind.Artists) emptyMap() else mapOf("item_types" to key), session)
        }
    }

    private fun paginate(kind: CatalogKind, page: (String) -> JSONObject): List<CatalogEntry> {
        val result = linkedMapOf<Long, CatalogEntry>()
        val visited = mutableSetOf("")
        val artist = kind == CatalogKind.Artists
        val key = collectionKey(kind)
        var cursor = ""
        repeat(200) {
            checkAudioRequest()
            val body = page(cursor)
            checkSession()
            val rows = if (artist) body.optJSONArray("artists") ?: body.optJSONArray("artist_collections")
                else body.optJSONArray("mixed_collections")
            val more = body.qishuiFlag("has_more")
            if (rows == null && (more || !success(body))) throw invalid()
            rows.objects().forEach { row ->
                val value = row.optJSONObject(key) ?: row.takeIf { artist } ?: return@forEach
                val mapped = if (kind == CatalogKind.Playlists) Qishui.playlistEntry(value) else Qishui.catalogEntry(value, kind)
                if (mapped != null) result.putIfAbsent(mapped.id, mapped)
            }
            if (!more) return result.values.toList()
            cursor = body.string("next_cursor")?.takeIf(visited::add) ?: throw invalid()
        }
        throw invalid()
    }

    fun likedIDs(): Set<String> {
        val liked = Qishui.playlists(session).firstOrNull(CatalogEntry::likedList) ?: return emptySet()
        checkSession()
        return Qishui.collection(liked).also { checkSession() }.mapTo(mutableSetOf(), Track::id)
    }

    private fun write(path: String, payload: JSONObject) {
        if (!success(post(path, payload))) throw invalid()
    }

    private fun post(path: String, payload: JSONObject): JSONObject {
        checkSession()
        return QishuiSigner.client.request("/luna/pc/me/$path", account = session, payload = payload)
    }

    private fun checkSession() {
        if (session["userid"] == null || !Qishui.hasSameSession(session)) throw SignerConfigurationChanged()
    }

    private fun media(track: Track): JSONArray {
        require(track.playbackProvider == MusicProvider.Qishui)
        return JSONArray().put(JSONObject().put("type", "track").put("id", track.id.substringAfter(':')))
    }

    private fun id(entry: CatalogEntry): String {
        require(entry.provider == MusicProvider.Qishui)
        return entry.remoteKey ?: entry.id.toString()
    }

    companion object {
        internal fun success(body: JSONObject): Boolean =
            (body.string("status_code") ?: body.optJSONObject("status_info")?.string("status_code")) == "0" ||
                !body.has("status_code") && body.optJSONObject("status_info")?.has("status_code") == false

        internal fun validatedName(name: String): String = name.trim().also {
            require(it.isNotEmpty() && it.codePointCount(0, it.length) <= 30) { "汽水歌单名须为 1 至 30 个字符" }
        }

        private fun collectionKey(kind: CatalogKind) = when (kind) {
            CatalogKind.Artists -> "artist"
            CatalogKind.Albums -> "album"
            CatalogKind.Playlists -> "playlist"
            CatalogKind.Songs -> throw IllegalArgumentException()
        }

        private fun invalid() = IOException("汽水曲库响应不完整")
    }
}

internal class QishuiLibraryStore(private val scope: CoroutineScope, private val expired: (String?) -> Unit) {
    val collections = mutableStateMapOf<CatalogKind, DiscoveryState>()
    var liked by mutableStateOf<Set<String>?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    private val requests = mutableMapOf<CatalogKind, Job>()
    private var likes: Job? = null
    private var mutation: Job? = null

    fun reset() {
        requests.values.forEach(Job::cancel)
        requests.clear()
        likes?.cancel()
        likes = null
        mutation?.cancel()
        mutation = null
        collections.clear()
        liked = null
        busy = false
        message = null
    }

    fun load(kind: CatalogKind, refresh: Boolean) {
        val session = Qishui.credentials.takeIf { it["userid"] != null } ?: return
        val previous = collections[kind]
        if (previous?.loading == true || previous != null && previous.error == null && !refresh) return
        collections[kind] = DiscoveryState(entries = previous?.entries.orEmpty(), loading = true)
        requests[kind] = scope.launch {
            try {
                val entries = runInterruptible(Dispatchers.IO) { QishuiLibrary(session).collections(kind) }
                if (Qishui.hasSameSession(session)) collections[kind] = DiscoveryState(entries = entries)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (Qishui.hasSameSession(session)) collections[kind] = DiscoveryState(entries = previous?.entries.orEmpty(),
                    error = messageFor(error, session))
            }
        }
    }

    fun loadLikes() {
        val session = Qishui.credentials.takeIf { it["userid"] != null } ?: return
        if (likes?.isActive == true || liked != null) return
        likes = scope.launch {
            try {
                val ids = runInterruptible(Dispatchers.IO) { QishuiLibrary(session).likedIDs() }
                if (Qishui.hasSameSession(session)) liked = ids
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (Qishui.hasSameSession(session)) message = messageFor(error, session)
            }
        }
    }

    fun setLiked(track: Track, onApplied: () -> Unit) {
        val previous = liked ?: return
        val save = track.id !in previous
        write(if (save) "已添加喜欢" else "已取消喜欢", { it.setLiked(track, save) }) {
            liked = if (save) previous + track.id else previous - track.id
            onApplied()
        }
    }

    fun setSaved(entry: CatalogEntry) {
        val previous = collections[entry.kind]?.takeIf { !it.loading && it.error == null } ?: return
        val save = previous.entries.none { it.matches(entry) }
        write(if (save) "已添加收藏" else "已取消收藏", { it.setSaved(entry, save) }) {
            val remaining = previous.entries.filterNot { it.matches(entry) }
            collections[entry.kind] = DiscoveryState(entries = if (save) listOf(entry) + remaining else remaining)
        }
    }

    fun write(label: String, operation: (QishuiLibrary) -> Unit, onApplied: () -> Unit) {
        val session = Qishui.credentials.takeIf { it["userid"] != null } ?: return
        if (busy) return
        busy = true
        message = null
        mutation = scope.launch {
            try {
                runInterruptible(Dispatchers.IO) { operation(QishuiLibrary(session)) }
                if (Qishui.hasSameSession(session)) {
                    message = label
                    onApplied()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (Qishui.hasSameSession(session)) message = messageFor(error, session)
            } finally {
                if (Qishui.hasSameSession(session)) busy = false
            }
        }
    }

    private fun messageFor(error: Exception, session: Map<String, String>): String {
        if (error is QishuiSessionExpired) expired(session["userid"])
        return when (error) {
            is SignerConsentRequired, is QishuiSessionExpired, is IllegalArgumentException -> error.localizedMessage.orEmpty()
            else -> "汽水曲库操作失败"
        }
    }
}

internal class QishuiSessionExpired : IOException("汽水登录已过期，请重新扫码")

// SPDX-License-Identifier: AGPL-3.0-or-later
// Implements the Coda v0.1.4 playback checkpoint and immutable queue formats.
package org.feoearth.coda

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.UUID

data class PlaybackOffer(
    val deviceID: String,
    val device: String,
    val queueRevision: String,
    val account: Long,
    val counter: Long,
    val track: Track,
    val index: Int,
    val position: Long,
    val repeat: String,
)

internal data class HandoffQueue(val tracks: List<Track>, val currentIndex: Int, val shuffle: Boolean)

internal object HandoffCodec {
    private const val appleEpoch = 978307200.0
    private const val maxTracks = 5000

    fun offer(
        tracks: List<Track>, index: Int, position: Long, repeat: String, account: Long,
        deviceID: String, device: String, revision: String, counter: Long,
    ): JSONObject {
        if (index !in tracks.indices || account <= 0 || counter <= 0) throw IOException("当前播放进度无效")
        val payload = JSONObject().put("accountID", account).put("queueRevision", revision).put("currentIndex", index)
            .put("currentTrack", trackRecord(tracks[index])).put("progress", position.coerceAtLeast(0) / 1_000.0)
            .put("repeatMode", repeat)
        return JSONObject().put("schemaVersion", 1).put("deviceName", device.take(80))
            .put("updatedAt", System.currentTimeMillis() / 1_000.0 - appleEpoch)
            .put("revision", JSONObject().put("counter", counter).put("deviceID", deviceID)).put("payload", payload)
    }

    fun parseOffer(json: JSONObject, expectedDevice: String, expectedAccount: Long): PlaybackOffer? {
        if (json.optInt("schemaVersion") != 1) return null
        val revision = json.optJSONObject("revision") ?: return null
        val deviceID = revision.optString("deviceID")
        val counter = revision.optLong("counter")
        if (!uuid(deviceID) || counter <= 0 || !deviceID.equals(expectedDevice, true)) return null
        val payload = json.optJSONObject("payload") ?: return null
        val account = payload.optLong("accountID")
        if (account != expectedAccount) return null
        val queueRevision = payload.optString("queueRevision")
        val index = payload.optInt("currentIndex", -1)
        val progress = payload.optDouble("progress")
        val repeat = payload.optString("repeatMode")
        if (!uuid(queueRevision) || index !in 0 until maxTracks || !progress.isFinite() ||
            progress < 0 || progress > 172800 || repeat !in setOf("off", "all", "one")
        ) return null
        val trackJSON = payload.optJSONObject("currentTrack") ?: return null
        val track = readTrack(trackJSON) ?: return null
        return PlaybackOffer(deviceID, json.optString("deviceName").take(80), queueRevision, account,
            counter, track, index, (progress * 1000.0).toLong(), repeat)
    }

    fun encodeQueue(tracks: List<Track>, account: Long): JSONObject {
        if (tracks.isEmpty() || tracks.size > maxTracks) throw IOException("同步队列超出限制")
        val index = linkedMapOf<Track, Int>()
        val table = JSONArray()
        val indices = JSONArray()
        for (track in tracks) {
            val indexValue = index.getOrPut(track) {
                val reference = table.length()
                table.put(trackRecord(track))
                reference
            }
            indices.put(indexValue)
        }
        return JSONObject().put("accountID", account).put("tracks", table).put("queue", indices)
            .put("orderedQueue", indices).put("playNext", JSONArray())
            .put("source", JSONObject().put("none", JSONObject()))
            .put("shuffled", false).put("automaticOrder", false).put("isFM", false)
    }

    fun decodeQueue(json: JSONObject, offer: PlaybackOffer): HandoffQueue {
        if (json.optLong("accountID") != offer.account) throw IOException("接续需要登录同一网易云账号")
        val table = json.optJSONArray("tracks") ?: throw IOException("同步歌曲数据缺失")
        val order = json.optJSONArray("orderedQueue") ?: throw IOException("同步队列数据缺失")
        val normal = json.optJSONArray("queue") ?: throw IOException("同步队列数据缺失")
        if (table.length() !in 1..maxTracks || order.length() !in 1..maxTracks || normal.length() != order.length()) {
            throw IOException("同步队列无效")
        }
        fun indices(items: JSONArray) = (0 until items.length()).map {
            items.optInt(it, -1).takeIf { index -> index in 0 until table.length() }
                ?: throw IOException("同步队列索引无效")
        }
        val base = indices(normal)
        val sorted = indices(order)
        if (base.groupingBy { it }.eachCount() != sorted.groupingBy { it }.eachCount()) {
            throw IOException("同步队列索引不一致")
        }
        val tracks = sorted.map { readTrack(table.optJSONObject(it)) ?: throw IOException("此队列包含未支持的歌曲来源") }
            .toMutableList()
        val exact = offer.index.takeIf { it in tracks.indices && tracks[it].id == offer.track.id }
            ?: tracks.indexOfFirst { it.id == offer.track.id }.takeIf { it >= 0 }
        if (exact != null) return HandoffQueue(tracks, exact, json.optBoolean("shuffled"))
        val position = offer.index.coerceIn(0, tracks.size)
        tracks.add(position, offer.track)
        return HandoffQueue(tracks, position, json.optBoolean("shuffled"))
    }

    private fun readTrack(json: JSONObject?): Track? {
        if (json == null || !json.isNull("platformSong") || json.optLong("id") <= 0) return null
        val track = Track.fromNetease(json)
        return track.takeIf { it.title.isNotBlank() }
    }

    private fun trackRecord(track: Track): JSONObject {
        val id = track.id.toLongOrNull()?.takeIf { it > 0 && track.localUri == null && !track.privateCloud }
            ?: throw IOException("当前队列只能在网易云曲目之间接续")
        val singers = JSONArray()
        track.artist.split(" / ").filter(String::isNotBlank).forEach {
            singers.put(JSONObject().put("id", 0).put("name", it))
        }
        val album = JSONObject().put("id", 0).put("name", track.album)
        if (track.artwork?.startsWith("https://") == true) album.put("picUrl", track.artwork)
        return JSONObject().put("id", id).put("name", track.title).put("ar", singers).put("al", album)
            .put("dt", track.duration.coerceAtLeast(0))
    }

    fun uuid(value: String): Boolean = value.length == 36 && runCatching { UUID.fromString(value) }.isSuccess
}

internal data class PortableSettings(val quality: AudioQuality, val translation: Boolean, val alwaysHighest: Boolean = false)

internal data class SettingRevision(val counter: Long, val deviceID: String) : Comparable<SettingRevision> {
    override fun compareTo(other: SettingRevision): Int =
        if (counter == other.counter) deviceID.compareTo(other.deviceID) else counter.compareTo(other.counter)

    fun encode() = JSONObject().put("counter", counter).put("deviceID", deviceID)

    companion object {
        fun decode(json: JSONObject?): SettingRevision? {
            val counter = json?.optLong("counter") ?: return null
            val device = json.optString("deviceID").uppercase(Locale.ROOT)
            return if (counter > 0 && HandoffCodec.uuid(device)) SettingRevision(counter, device) else null
        }
    }
}

internal object PortableSettingsCodec {
    const val QUALITY = "settings.audioQuality"
    const val HIGHEST_QUALITY = "settings.alwaysHighestAudioQuality"
    const val TRANSLATION = "settings.showLyricsTranslation"

    fun encode(value: Any, revision: SettingRevision): JSONObject {
        val type = when (value) {
            is String -> "string"
            is Boolean -> "boolean"
            else -> error("Unsupported settings value")
        }
        return JSONObject().put("value", JSONObject().put(type, JSONObject().put("_0", value)))
            .put("revision", revision.encode())
    }

    fun decode(key: String, edit: JSONObject?): Pair<SettingRevision, Any>? {
        val revision = SettingRevision.decode(edit?.optJSONObject("revision")) ?: return null
        val value = edit?.optJSONObject("value") ?: return null
        val parsed = when (key) {
            QUALITY -> value.optJSONObject("string")?.opt("_0")?.takeIf { it is String && AudioQuality.entries.any { tier -> tier.wire == it } }
            HIGHEST_QUALITY, TRANSLATION -> value.optJSONObject("boolean")?.opt("_0")?.takeIf { it is Boolean }
            else -> null
        } ?: return null
        return revision to parsed
    }
}

internal class PlaybackSync(private val context: Context) {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences("coda", Context.MODE_PRIVATE)
    private val permission = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    val connected: Boolean get() = preferences.getString("sync-directory", null) != null

    private val deviceID: String
        get() = preferences.getString("sync-device", null) ?: UUID.randomUUID().toString().uppercase(Locale.ROOT).also {
            check(preferences.edit().putString("sync-device", it).commit())
        }

    @Synchronized
    fun connect(uri: Uri) {
        if (preferences.getString("sync-directory", null) == uri.toString()) return
        resolver.takePersistableUriPermission(uri, permission)
        try {
            val root = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("无法打开同步文件夹")
            val folder = codaFolder(root, create = true)
            validate(folder, create = true)
            val previous = preferences.getString("sync-directory", null)
            check(preferences.edit().putString("sync-directory", uri.toString()).commit())
            previous?.let { runCatching { resolver.releasePersistableUriPermission(Uri.parse(it), permission) } }
        } catch (error: Exception) {
            runCatching { resolver.releasePersistableUriPermission(uri, permission) }
            throw error
        }
    }

    @Synchronized
    fun disconnect() {
        val uri = preferences.getString("sync-directory", null) ?: return
        check(preferences.edit().remove("sync-directory").commit())
        runCatching { resolver.releasePersistableUriPermission(Uri.parse(uri), permission) }
    }

    @Synchronized
    fun offers(account: Long): List<PlaybackOffer> =
        root().findFile("Devices")?.listFiles().orEmpty().mapNotNull { folder ->
            val id = folder.name ?: return@mapNotNull null
            if (!folder.isDirectory || !HandoffCodec.uuid(id) || id.equals(deviceID, true)) return@mapNotNull null
            val pointer = folder.findFile("playback.json") ?: folder.findFile("playback.previous.json") ?: return@mapNotNull null
            runCatching { HandoffCodec.parseOffer(read(pointer), id, account) }.getOrNull()
        }.sortedWith(compareByDescending<PlaybackOffer> { it.counter }.thenByDescending { it.deviceID })

    @Synchronized
    fun publish(account: Long, tracks: List<Track>, index: Int, position: Long, repeat: String) {
        val devices = directory(root(), "Devices")
        val device = directory(devices, deviceID)
        val queues = directory(device, "Queues")
        val current = HandoffCodec.encodeQueue(tracks, account)
        val previous = device.findFile("playback.json")?.let { runCatching { read(it) }.getOrNull() }
        val priorRevision = previous?.optJSONObject("payload")?.optString("queueRevision")?.takeIf(HandoffCodec::uuid)
        val existing = priorRevision?.let { queues.findFile("$it.json") }
        val same = existing?.let { runCatching { read(it).toString() == current.toString() }.getOrDefault(false) } == true
        val queue = if (same) requireNotNull(priorRevision) else UUID.randomUUID().toString().uppercase(Locale.ROOT)
        if (!same) writeNew(queues, "$queue.json", current)
        val maxRemote = devices.listFiles().asSequence().filter { it.isDirectory && HandoffCodec.uuid(it.name.orEmpty()) }
            .mapNotNull { it.findFile("playback.json") }.mapNotNull { item ->
                runCatching { read(item).optJSONObject("revision")?.optLong("counter") }.getOrNull()
            }.maxOrNull() ?: 0L
        val counter = maxOf(preferences.getLong("sync-counter", 0L), maxRemote)
        if (counter !in 0 until Long.MAX_VALUE) throw IOException("同步版本无效")
        val checkpoint = HandoffCodec.offer(tracks, index, position, repeat, account,
            deviceID, Build.MODEL, queue, counter + 1)
        if (Netease.activeAccountID != account) throw IOException("同步账号已切换")
        replaceRecord(device, "playback", checkpoint)
        preferences.edit().putLong("sync-counter", counter + 1).apply()
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        queues.listFiles().filter { item ->
            val name = item.name.orEmpty()
            item.isFile && name.endsWith(".json") && HandoffCodec.uuid(name.removeSuffix(".json")) &&
                name != "$queue.json" && name != "$priorRevision.json" && item.lastModified() in 1 until cutoff
        }.forEach { it.delete() }
    }

    @Synchronized
    fun load(offer: PlaybackOffer): HandoffQueue {
        val workspace = root().findFile("Devices") ?: throw IOException("同步文件夹不可用")
        val device = workspace.listFiles().firstOrNull { it.name.equals(offer.deviceID, true) }
            ?: throw IOException("设备同步目录已移除")
        val queue = device.findFile("Queues")?.findFile("${offer.queueRevision}.json")
            ?: throw IOException("其他设备的队列尚未同步")
        return HandoffCodec.decodeQueue(read(queue), offer)
    }

    @Synchronized
    fun syncPreferences(local: PortableSettings, dirty: Set<String>): PortableSettings {
        val devices = directory(root(), "Devices")
        val freshest = mutableMapOf<String, Pair<SettingRevision, Any>>()
        var observed = preferences.getLong("sync-counter", 0L)
        val keys = listOf(PortableSettingsCodec.QUALITY, PortableSettingsCodec.HIGHEST_QUALITY, PortableSettingsCodec.TRANSLATION)
        for (device in devices.listFiles()) {
            if (!device.isDirectory || !HandoffCodec.uuid(device.name.orEmpty())) continue
            val pointer = device.findFile("preferences.json") ?: device.findFile("preferences.previous.json") ?: continue
            val record = runCatching { read(pointer) }.getOrNull() ?: continue
            if (record.optInt("schemaVersion") != 1) continue
            val revision = SettingRevision.decode(record.optJSONObject("revision")) ?: continue
            if (!revision.deviceID.equals(device.name, true)) continue
            observed = maxOf(observed, revision.counter)
            val fields = record.optJSONObject("payload")?.optJSONObject("fields") ?: continue
            for (key in keys) {
                val edit = PortableSettingsCodec.decode(key, fields.optJSONObject(key)) ?: continue
                observed = maxOf(observed, edit.first.counter)
                if (freshest[key]?.first?.let { it >= edit.first } != true) freshest[key] = edit
            }
        }
        if (observed !in 0 until Long.MAX_VALUE) throw IOException("同步版本无效")
        val counter = SettingRevision(observed + 1, deviceID)
        val values = mapOf(PortableSettingsCodec.QUALITY to local.quality.wire,
            PortableSettingsCodec.HIGHEST_QUALITY to local.alwaysHighest,
            PortableSettingsCodec.TRANSLATION to local.translation)
        val fields = JSONObject()
        for ((key, value) in values) {
            val remote = freshest[key]
            if (key !in dirty && remote != null) fields.put(key, PortableSettingsCodec.encode(remote.second, remote.first))
            else fields.put(key, PortableSettingsCodec.encode(value, counter))
        }
        val record = JSONObject().put("schemaVersion", 1).put("revision", counter.encode())
            .put("deviceName", Build.MODEL.take(80)).put("updatedAt", System.currentTimeMillis() / 1_000.0 - 978307200.0)
            .put("payload", JSONObject().put("fields", fields))
        replaceRecord(directory(devices, deviceID), "preferences", record)
        preferences.edit().putLong("sync-counter", counter.counter).apply()
        val quality = PortableSettingsCodec.decode(PortableSettingsCodec.QUALITY, fields.optJSONObject(PortableSettingsCodec.QUALITY))
            ?.second as? String
        val translation = PortableSettingsCodec.decode(PortableSettingsCodec.TRANSLATION,
            fields.optJSONObject(PortableSettingsCodec.TRANSLATION))?.second as? Boolean
        val highest = PortableSettingsCodec.decode(PortableSettingsCodec.HIGHEST_QUALITY,
            fields.optJSONObject(PortableSettingsCodec.HIGHEST_QUALITY))?.second as? Boolean
        return PortableSettings(AudioQuality.parse(quality) ?: local.quality, translation ?: local.translation,
            highest ?: local.alwaysHighest)
    }

    private fun replaceRecord(parent: DocumentFile, name: String, json: JSONObject) {
        val temporary = writeNew(parent, "$name-${UUID.randomUUID()}.json", json)
        val previous = parent.findFile("$name.json")
        val backupName = "$name.previous.json"
        val backup = parent.findFile(backupName)
        if (backup != null && previous != null) backup.delete()
        if (previous != null && !previous.renameTo(backupName)) {
            temporary.delete()
            throw IOException("文件提供方无法更新同步数据")
        }
        if (!temporary.renameTo("$name.json")) {
            previous?.renameTo("$name.json")
            temporary.delete()
            throw IOException("文件提供方无法提交同步数据")
        }
    }

    private fun writeNew(parent: DocumentFile, name: String, json: JSONObject): DocumentFile {
        val document = parent.createFile("application/octet-stream", name) ?: throw IOException("无法创建同步文件")
        try {
            val stream = resolver.openOutputStream(document.uri) ?: throw IOException("无法写入同步文件")
            stream.use { it.write(json.toString().toByteArray()) }
            if (document.name != name && !document.renameTo(name)) throw IOException("文件提供方无法保留同步文件名")
            return document
        } catch (error: Exception) {
            document.delete()
            throw error
        }
    }

    private fun root(): DocumentFile {
        val uri = preferences.getString("sync-directory", null) ?: throw IOException("请先选择同步文件夹")
        val folder = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: throw IOException("同步文件夹不可用")
        return codaFolder(folder, create = false).also { validate(it, create = false) }
    }

    private fun codaFolder(parent: DocumentFile, create: Boolean): DocumentFile {
        if (parent.name == "Coda" || parent.findFile("repository.json") != null) return parent
        return parent.findFile("Coda")?.takeIf { it.isDirectory }
            ?: if (create) directory(parent, "Coda") else throw IOException("同步文件夹不可用")
    }

    private fun validate(folder: DocumentFile, create: Boolean) {
        val file = folder.findFile("repository.json")
        if (file == null && create) {
            writeNew(folder, "repository.json", JSONObject().put("application", "Coda").put("schemaVersion", 1))
            return
        }
        val manifest = file?.let(::read) ?: throw IOException("同步文件夹缺少清单")
        if (manifest.optString("application") != "Coda" || manifest.optInt("schemaVersion") != 1) {
            throw IOException("不支持的同步文件格式")
        }
    }

    private fun directory(parent: DocumentFile, name: String): DocumentFile =
        parent.findFile(name)?.takeIf { it.isDirectory } ?: parent.createDirectory(name)
        ?: throw IOException("无法创建同步文件夹")

    private fun read(document: DocumentFile): JSONObject {
        val stream = resolver.openInputStream(document.uri) ?: throw IOException("同步文件不可用")
        val data = stream.use { input ->
            val target = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val length = input.read(buffer)
                if (length < 0) break
                if (target.size() + length > 12 * 1024 * 1024) throw IOException("同步文件过大")
                target.write(buffer, 0, length)
            }
            target.toString("UTF-8")
        }
        return JSONObject(data)
    }
}

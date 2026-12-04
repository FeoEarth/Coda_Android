// SPDX-License-Identifier: AGPL-3.0-or-later
// Eligibility and integrity rules adapted from Coda's NeteaseAPI.swift and OfflineAudio.swift.
package org.feoearth.coda

import android.content.Context
import android.util.AtomicFile
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.io.IOException
import java.net.URI

internal data class DownloadResource(val uri: URI, val bytes: Long, val md5: String, val referer: String = "https://music.163.com/")

internal class OfflineLibrary(private val context: Context) {
    private fun root(account: String) = File(context.filesDir, "offline/$account")

    fun directory(account: String, track: String): File = File(root(account), track)

    fun playableFile(account: String, track: String): File? {
        val folder = directory(account, track)
        val file = File(folder, "audio")
        return file.takeIf { File(folder, "metadata.json").isFile && it.isFile && it.length() > 0 }
    }

    fun tracks(account: String): List<Track> = root(account).listFiles().orEmpty().mapNotNull { directory ->
        val id = directory.name
        if (playableFile(account, id) == null) return@mapNotNull null
        runCatching { Track.fromJson(JSONObject(AtomicFile(File(directory, "metadata.json")).readFully().toString(Charsets.UTF_8))) }
            .getOrNull()
    }.sortedBy(Track::title)

    fun commit(account: String, track: Track, temp: File) {
        val dir = directory(account, track.id)
        val audio = File(dir, "audio")
        val metadata = AtomicFile(File(dir, "metadata.json"))
        try {
            if (!temp.renameTo(audio)) throw IOException("无法保存音频")
            val stream = metadata.startWrite()
            try {
                stream.write(track.toJson().toString().toByteArray())
                metadata.finishWrite(stream)
            } catch (error: Exception) {
                metadata.failWrite(stream)
                throw error
            }
        } catch (error: Exception) {
            audio.delete()
            throw error
        }
    }

    fun remove(account: String, track: String) {
        directory(account, track).deleteRecursively()
    }
}

class AudioDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = inputData.getString("scope") ?: inputData.getLong("account", 0).takeIf { it > 0 }?.toString()
            ?: return@withContext Result.failure()
        val track = runCatching { Track.fromJson(JSONObject(inputData.getString("track").orEmpty())) }.getOrNull()
            ?: return@withContext Result.failure()
        val trackID = track.id
        val kugou = trackID.matches(Regex("kugou:[0-9a-f]{32}"))
        val accountID = account.removePrefix("kugou-").toLongOrNull()?.takeIf { it > 0 }
            ?: return@withContext Result.failure()
        if (account != (if (kugou) "kugou-$accountID" else accountID.toString()) ||
            (!kugou && trackID.toLongOrNull()?.let { it > 0 && it.toString() == trackID } != true)) {
            return@withContext Result.failure()
        }
        val library = OfflineLibrary(applicationContext)
        if (library.playableFile(account, trackID) != null) return@withContext Result.success()
        val directory = library.directory(account, trackID)
        if (!directory.mkdirs() && !directory.isDirectory) return@withContext Result.failure()
        try {
            RandomAccessFile(File(directory, "transfer.lock"), "rw").use { file ->
                val lock = try { file.channel.tryLock() } catch (_: java.nio.channels.OverlappingFileLockException) { null }
                if (lock == null) return@withContext Result.retry()
                lock.use {
                    if (library.playableFile(account, trackID) != null) return@withContext Result.success()
                    fetchAndCommit(account, accountID, track, kugou, directory, library)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: TrackUnavailable) {
            failure("音乐平台未提供可校验的完整音频")
        } catch (_: InvalidAudioTransfer) {
            failure("下载音频未通过完整性验证")
        } catch (_: IOException) {
            if (runAttemptCount < 2) Result.retry() else failure("下载失败，请检查网络与剩余空间")
        } catch (_: Exception) {
            failure("下载失败")
        }
    }

    private suspend fun fetchAndCommit(
        account: String, accountID: Long, track: Track, kugou: Boolean, directory: File, library: OfflineLibrary,
    ): Result {
        val vault = AccountVault(applicationContext)
        val resource = if (kugou) {
            val credentials = vault.providerSession(MusicProvider.Kugou)
            if (credentials["userid"]?.toLongOrNull() != accountID) return failure("账号已切换，请重新开始下载")
            Library(applicationContext).preferences.getString("kugou-mid", null)?.let { Kugou.mid = it }
            Kugou.download(track, credentials, AudioQuality.fromWire(inputData.getString("quality")))
        } else {
            val cookies = vault.load()
            if (Netease.account(cookies)?.id != accountID) return failure("账号已切换，请重新开始下载")
            Netease.configure(applicationContext)
            Netease.download(track, cookies, AudioQuality.fromWire(inputData.getString("quality")))
        }
        val partial = File(directory, "audio-${resource.md5.lowercase()}-${resource.bytes}.part")
        directory.listFiles().orEmpty().filter { it.name.endsWith(".part") && it != partial }.forEach { it.delete() }
        val transfer = AudioTransfer(resource, partial)
        try {
            transfer.download { setProgress(workDataOf("percent" to it)) }
        } catch (error: InvalidAudioTransfer) {
            partial.delete()
            throw error
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val stillSignedIn = if (kugou) vault.providerSession(MusicProvider.Kugou)["userid"]?.toLongOrNull() == accountID
            else vault.profile()?.id == accountID
        if (!stillSignedIn) {
            partial.delete()
            return failure("账号已切换，请重新开始下载")
        }
        library.commit(account, track, partial)
        return Result.success()
    }

    private fun failure(message: String): Result = Result.failure(workDataOf("message" to message))

    companion object {
        const val TAG = "netease-download"
        fun name(account: String, id: String) = "$TAG:$account:$id"
    }
}

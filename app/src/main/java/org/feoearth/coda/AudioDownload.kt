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
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal data class DownloadResource(val uri: URI, val bytes: Long, val md5: String)

internal class OfflineLibrary(private val context: Context) {
    private fun root(account: Long) = File(context.filesDir, "offline/$account")

    fun directory(account: Long, track: Long): File = File(root(account), track.toString())

    fun playableFile(account: Long, track: Long): File? {
        val folder = directory(account, track)
        val file = File(folder, "audio")
        return file.takeIf { File(folder, "metadata.json").isFile && it.isFile && it.length() > 0 }
    }

    fun tracks(account: Long): List<Track> = root(account).listFiles().orEmpty().mapNotNull { directory ->
        val id = directory.name.toLongOrNull() ?: return@mapNotNull null
        if (playableFile(account, id) == null) return@mapNotNull null
        runCatching { Track.fromJson(JSONObject(AtomicFile(File(directory, "metadata.json")).readFully().toString(Charsets.UTF_8))) }
            .getOrNull()
    }.sortedBy(Track::title)

    fun commit(account: Long, track: Track, temp: File) {
        val dir = directory(account, track.id.toLong())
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

    fun remove(account: Long, track: Long) {
        directory(account, track).deleteRecursively()
    }
}

class AudioDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = inputData.getLong("account", 0).takeIf { it > 0 } ?: return@withContext Result.failure()
        val track = runCatching { Track.fromJson(JSONObject(inputData.getString("track").orEmpty())) }.getOrNull()
            ?: return@withContext Result.failure()
        val trackID = track.id.toLongOrNull()?.takeIf { it > 0 } ?: return@withContext Result.failure()
        val library = OfflineLibrary(applicationContext)
        if (library.playableFile(account, trackID) != null) return@withContext Result.success()
        val directory = library.directory(account, trackID)
        if (!directory.mkdirs() && !directory.isDirectory) return@withContext Result.failure()
        val temp = File.createTempFile("audio-", ".part", directory)
        try {
            val cookies = AccountVault(applicationContext).load()
            if (Netease.account(cookies)?.id != account) return@withContext failure("账号已切换，请重新开始下载")
            val resource = Netease.download(track, cookies)
            val connection = resource.uri.toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Referer", "https://music.163.com/")
                if (connection.responseCode != 200) return@withContext failure("下载服务器暂时不可用")
                val digest = MessageDigest.getInstance("MD5")
                var downloaded = 0L
                var lastProgress = -1
                connection.inputStream.use { input ->
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val length = input.read(buffer)
                            if (length == -1) break
                            downloaded += length
                            if (downloaded > resource.bytes) return@withContext failure("下载内容大小不匹配")
                            digest.update(buffer, 0, length)
                            output.write(buffer, 0, length)
                            val progress = (downloaded * 100L / resource.bytes).toInt()
                            if (progress >= lastProgress + 5) {
                                setProgress(workDataOf("percent" to progress))
                                lastProgress = progress
                            }
                        }
                    }
                }
                val checksum = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                if (downloaded != resource.bytes || !checksum.equals(resource.md5, true)) {
                    return@withContext failure("下载音频未通过完整性验证")
                }
            } finally {
                connection.disconnect()
            }
            ensureActive()
            library.commit(account, track, temp)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: TrackUnavailable) {
            failure("网易云音乐未授予这首歌的下载权限")
        } catch (error: IOException) {
            if (runAttemptCount < 2) Result.retry() else failure("下载失败，请检查网络与剩余空间")
        } catch (error: Exception) {
            failure("下载失败")
        } finally {
            temp.delete()
        }
    }

    private fun failure(message: String): Result = Result.failure(workDataOf("message" to message))

    companion object {
        const val TAG = "netease-download"
        fun name(account: Long, id: String) = "$TAG:$account:$id"
    }
}

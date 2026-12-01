// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.Locale

internal class InvalidAudioTransfer : IOException()

internal class AudioTransfer(private val resource: DownloadResource, private val partial: File) {
    suspend fun download(progress: suspend (Int) -> Unit) {
        val expected = resource.bytes
        if (partial.length() > expected) throw InvalidAudioTransfer()
        if (partial.length() < expected) receive(progress)
        val digest = MessageDigest.getInstance("MD5")
        partial.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            var count = input.read(buffer)
            while (count != -1) {
                currentCoroutineContext().ensureActive()
                digest.update(buffer, 0, count)
                count = input.read(buffer)
            }
        }
        val checksum = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
        if (!checksum.equals(resource.md5, true)) throw InvalidAudioTransfer()
        progress(100)
    }

    private suspend fun receive(progress: suspend (Int) -> Unit) {
        val offset = partial.length()
        val connection = resource.uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Referer", resource.referer)
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
            val start = when (connection.responseCode) {
                200 -> 0L
                206 -> offset.takeIf { matchesRange(connection.getHeaderField("Content-Range"), it, resource.bytes) }
                    ?: throw InvalidAudioTransfer()
                416 -> throw InvalidAudioTransfer()
                else -> throw IOException("下载服务器暂时不可用")
            }
            var downloaded = start
            var lastProgress = (start * 100L / resource.bytes).toInt() - 5
            connection.inputStream.use { input ->
                FileOutputStream(partial, start > 0).buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var count = input.read(buffer)
                    while (count != -1) {
                        currentCoroutineContext().ensureActive()
                        downloaded += count
                        if (downloaded > resource.bytes) throw InvalidAudioTransfer()
                        output.write(buffer, 0, count)
                        val percent = (downloaded * 100L / resource.bytes).toInt().coerceAtMost(99)
                        if (percent >= lastProgress + 5) {
                            progress(percent)
                            lastProgress = percent
                        }
                        count = input.read(buffer)
                    }
                }
            }
            if (downloaded != resource.bytes) throw IOException("音频传输中断")
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        fun matchesRange(header: String?, start: Long, bytes: Long) =
            bytes > 0 && start in 0 until bytes && header == "bytes $start-${bytes - 1}/$bytes"
    }
}

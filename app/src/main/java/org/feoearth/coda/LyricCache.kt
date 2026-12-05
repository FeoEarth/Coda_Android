// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class LyricChoice(val source: LyricSource = LyricSource.Automatic, val recording: Track? = null)

internal data class LyricRequest(
    val track: Track,
    val choice: LyricChoice = LyricChoice(),
    val localNetwork: Boolean = false,
    val folder: String? = null,
) {
    val onlineAllowed get() = track.localUri == null || localNetwork || choice.source in LyricSource.online

    val cacheKey get() = listOf(track.id, track.title, track.artist, track.album, track.duration, track.isrc,
        track.localFilename, track.aliases, track.artists, track.providerSongID, track.mediaMid, choice.source.name, choice.recording?.id,
        choice.recording?.title, folder.takeIf { track.localUri != null }).joinToString("\u0000")
}

internal data class CachedLyrics(val selection: LyricSelection, val savedAt: Long) {
    fun fresh(now: Long): Boolean {
        val lifetime = if (selection.canFinishEarly) 7 * 86_400_000L else 12 * 3_600_000L
        return now - savedAt in 0 until lifetime
    }
}

/** User imports are independent of the evictable provider cache. */
internal class LyricCache(
    private val root: File,
    private val maxFiles: Int = 160,
    private val maxBytes: Long = 16L * 1024 * 1024,
) {
    private val results = File(root, "matches-v3")
    private val imports = File(root, "imports")

    @Synchronized
    fun read(key: String): CachedLyrics? {
        val file = File(results, "${digest(key)}.json")
        val json = readJson(file) ?: return null
        val result = runCatching { CachedLyrics(decodeSelection(json), json.getLong("savedAt")) }.getOrNull()
        if (result == null) file.delete() else file.setLastModified(System.currentTimeMillis())
        return result
    }

    @Synchronized
    fun write(key: String, selection: LyricSelection, now: Long) {
        val file = File(results, "${digest(key)}.json")
        val content = encodeSelection(selection).put("savedAt", now)
        writeJson(file, content)
        val files = results.listFiles { item -> item.extension == "json" }.orEmpty().sortedByDescending(File::lastModified)
        var cumulative = 0L
        for ((index, entry) in files.withIndex()) {
            cumulative += entry.length()
            if (index >= maxFiles || cumulative > maxBytes) entry.delete()
        }
    }

    @Synchronized
    fun imported(trackId: String): LyricDocument? = readJson(File(imports, "${digest(trackId)}.json"))
        ?.let { runCatching { decodeDocument(it) }.getOrNull() }

    @Synchronized
    fun keepImport(trackId: String, document: LyricDocument) =
        writeJson(File(imports, "${digest(trackId)}.json"), encodeDocument(document))

    private fun readJson(file: File): JSONObject? {
        if (!file.isFile || file.length() !in 1..MaxEntryBytes) return null
        return runCatching { file.inputStream().use { JSONObject(readLyricBytes(it).toString(Charsets.UTF_8)) } }.getOrNull()
    }

    private fun writeJson(file: File, content: JSONObject) {
        val bytes = content.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MaxEntryBytes || Thread.currentThread().isInterrupted) throw IOException("无法保存歌词缓存")
        val directory = requireNotNull(file.parentFile)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建歌词缓存目录")
        val temp = File.createTempFile("lyrics-", ".tmp", directory)
        try {
            temp.outputStream().use { it.write(bytes) }
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    private fun digest(raw: String) = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun encodeSelection(item: LyricSelection) = JSONObject()
        .put("source", item.source.name).put("recording", item.recording?.lyricReference()?.toJson())
        .put("confidence", item.match.confidence.name).put("match", item.match.score)
        .put("delta", item.match.durationDifference).put("lyrics", encodeDocument(item.document))
        .put("quality", JSONObject().put("words", item.quality.wordCoverage).put("text", item.quality.completeness)
            .put("timing", item.quality.timeline).put("annotations", item.quality.annotations).put("lines", item.quality.lineCount))
        .put("supplemental", JSONArray(item.supplementalSources.map(LyricSource::name)))

    private fun decodeSelection(json: JSONObject): LyricSelection {
        val quality = json.getJSONObject("quality")
        return LyricSelection(
            LyricSource.valueOf(json.getString("source")), json.optJSONObject("recording")?.let(Track::fromJson),
            decodeDocument(json.getJSONObject("lyrics")),
            LyricMatch(json.getDouble("match"), LyricConfidence.valueOf(json.getString("confidence")),
                json.optLong("delta").takeIf { json.has("delta") }),
            LyricQuality(quality.getDouble("words"), quality.getDouble("text"), quality.getDouble("timing"),
                quality.getDouble("annotations"), quality.getInt("lines")),
            json.optJSONArray("supplemental").lyricNames().mapNotNull { name -> LyricSource.entries.firstOrNull { it.name == name } }.toSet(),
        )
    }

    private fun encodeDocument(document: LyricDocument) = JSONObject().put("plain", document.plain)
        .put("instrumental", document.instrumental).put("rows", JSONArray(document.lines.map { row ->
            JSONObject().put("at", row.time).put("text", row.text).put("duration", row.duration)
                .put("translation", row.translation).put("reading", row.romanization)
                .put("words", JSONArray(row.syllables.map { word -> JSONArray(listOf(word.time, word.duration, word.text, word.timing.name, word.authoredOnset)) }))
        }))

    private fun decodeDocument(json: JSONObject): LyricDocument = LyricDocument(
        json.optJSONArray("rows").objects().map { row ->
            val words = row.optJSONArray("words")
            LyricLine(row.getLong("at"), row.getString("text"), row.string("translation"), row.string("reading"),
                (0 until (words?.length() ?: 0)).mapNotNull { index ->
                    words?.optJSONArray(index)?.let { word ->
                        val origin = LyricTimingOrigin.entries.firstOrNull { it.name == word.optString(3) } ?: LyricTimingOrigin.Original
                        LyricSyllable(word.getLong(0), word.getLong(1), word.getString(2), origin,
                            word.optBoolean(4, origin == LyricTimingOrigin.Original))
                    }
                }, row.optLong("duration").takeIf { row.has("duration") })
        },
        json.string("plain"), json.optBoolean("instrumental"),
    )

    private companion object {
        const val MaxEntryBytes = 2L * 1024 * 1024
    }
}

// Source URLs, account tokens, local locations and artwork never belong to a
// stored cross-platform match. Keep only the fields needed to identify it again.
internal fun Track.lyricReference() = copy(artwork = null, providerToken = null,
    qualityHashes = emptyMap(), localUri = null, localFilename = null)

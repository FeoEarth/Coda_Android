// SPDX-License-Identifier: AGPL-3.0-or-later
// EAPI routes and request flags from Coda's NeteaseAPI.swift.
package org.feoearth.coda

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

internal object NeteaseLyrics {
    fun load(id: Long, request: (String, JSONObject) -> JSONObject): TrackLyrics {
        val modern = try {
            decode(request("/song/lyric/v1", JSONObject().put("id", id).put("cp", false)
                .put("lv", 0).put("tv", 0).put("rv", 0).put("kv", 0).put("yv", 0).put("ytv", 0).put("yrv", 0)))
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
        if (modern?.instrumental == true || modern?.let(::hasWords) == true) return modern
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val legacy = try {
            decode(request("/song/lyric", JSONObject().put("id", id).put("lv", -1)
                .put("tv", -1).put("rv", -1).put("kv", -1).put("_nmclfl", 1)))
        } catch (error: IOException) {
            return modern?.takeIf { it.original.isNotBlank() || it.timed.isNotBlank() } ?: throw error
        } catch (error: JSONException) {
            return modern?.takeIf { it.original.isNotBlank() || it.timed.isNotBlank() } ?: throw error
        }
        return if (modern == null) legacy else modern.copy(
            original = modern.original.ifBlank { legacy.original },
            translation = modern.translation.ifBlank { legacy.translation },
            timed = modern.timed.ifBlank { legacy.timed },
            romanization = modern.romanization.ifBlank { legacy.romanization },
            instrumental = modern.original.isBlank() && legacy.instrumental,
            additionalTiming = (modern.additionalTiming + legacy.additionalTiming + listOf(legacy.timed))
                .filter { it.isNotBlank() && it != modern.timed }.distinct(),
            timedTranslation = modern.timedTranslation.ifBlank { legacy.timedTranslation },
            timedRomanization = modern.timedRomanization.ifBlank { legacy.timedRomanization },
        )
    }

    private fun hasWords(payload: TrackLyrics): Boolean {
        if (payload.timed.isBlank() && payload.additionalTiming.isEmpty()) return false
        val lines = Lyrics.document(payload).lines.filterNot(LyricLine::isInterlude)
        return lines.isNotEmpty() && lines.count(LyricLine::hasPlayableWordTiming) * 5 >= lines.size * 4
    }

    private fun decode(body: JSONObject): TrackLyrics {
        fun lyric(vararg fields: String): String = fields.firstNotNullOfOrNull { field ->
            body.optJSONObject(field)?.optString("lyric")?.takeIf { it.isNotBlank() && it != "null" }
        }.orEmpty()
        return TrackLyrics(lyric("lrc"), lyric("tlyric"), lyric("yrc"), lyric("romalrc"),
            instrumental = body.optBoolean("pureMusic"),
            additionalTiming = listOf(lyric("klyric")).filter(String::isNotBlank),
            timedTranslation = lyric("ytlrc", "ytlyric"), timedRomanization = lyric("yromalrc", "yromalyric"))
    }
}

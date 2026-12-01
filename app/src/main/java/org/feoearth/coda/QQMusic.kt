// SPDX-License-Identifier: AGPL-3.0-or-later
// Search, lyric and anonymous vkey wire formats adapted from Coda's QQMusicAPI.swift.
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Base64

internal object QQMusic {
    private const val PLAYER = "https://y.qq.com/portal/player.html"
    private val midFormat = Regex("[A-Za-z0-9]{1,32}")
    private val guid = (1_000_000_000L..9_999_999_999L).random().toString()

    fun search(keyword: String): List<Track> {
        val response = get("https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp",
            mapOf("format" to "json", "w" to keyword, "n" to "30", "p" to "1", "t" to "0"))
        val songs = response.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
        return (0 until (songs?.length() ?: 0)).mapNotNull { index ->
            val song = songs?.optJSONObject(index) ?: return@mapNotNull null
            val mid = song.optString("songmid").takeIf(midFormat::matches) ?: return@mapNotNull null
            val singers = song.optJSONArray("singer")
            val artist = (0 until (singers?.length() ?: 0)).mapNotNull {
                singers?.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank)
            }.joinToString(" / ")
            val albumMid = song.optString("albummid", song.optString("albumMID")).takeIf(midFormat::matches)
            val mediaMid = song.optJSONObject("file")?.optString("media_mid")?.takeIf(midFormat::matches)
                ?: song.optString("strMediaMid").takeIf(midFormat::matches)
                ?: song.optString("media_mid").takeIf(midFormat::matches)
            Track("qq:$mid", song.optString("songname"), artist, song.optString("albumname"),
                albumMid?.let { "https://y.gtimg.cn/music/photo_new/T002R300x300M000$it.jpg" },
                song.optLong("interval") * 1000L, mediaMid = mediaMid)
        }.distinctBy(Track::id)
    }

    fun stream(mid: String, mediaMid: String?): URI {
        if (!midFormat.matches(mid)) throw TrackUnavailable()
        val preferred = mediaMid?.takeIf(midFormat::matches) ?: mid
        val names = listOf("M500$mid$preferred.mp3", "M500$preferred.mp3", "M500$mid$mid.mp3", "M500$mid.mp3").distinct()
        val comm = JSONObject().put("uin", 0).put("format", "json").put("ct", 24).put("cv", 0).put("g_tk", 5381)
        val params = JSONObject().put("filename", JSONArray(names)).put("guid", guid)
            .put("songmid", JSONArray(List(names.size) { mid })).put("songtype", JSONArray(List(names.size) { 0 }))
            .put("uin", "0").put("loginflag", 0).put("platform", "20")
        val request = JSONObject().put("comm", comm).put("req_0",
            JSONObject().put("module", "vkey.GetVkeyServer").put("method", "CgiGetVkey").put("param", params))
        val answer = get("https://u.y.qq.com/cgi-bin/musicu.fcg", mapOf("format" to "json", "data" to request.toString()))
            .optJSONObject("req_0")?.optJSONObject("data") ?: throw TrackUnavailable()
        val resources = answer.optJSONArray("midurlinfo") ?: throw TrackUnavailable()
        val hosts = answer.optJSONArray("sip")
        val bases = (0 until (hosts?.length() ?: 0)).mapNotNull {
            parseHttps(hosts?.optString(it).orEmpty())
        }
        for (index in 0 until resources.length()) {
            val path = resources.optJSONObject(index)?.optString("purl").orEmpty()
            if (path.isEmpty()) continue
            parseHttps(path)?.let { return it }
            if (path.startsWith("//")) continue
            for (base in bases) {
                val uri = runCatching { base.resolve(path) }.getOrNull() ?: continue
                if (uri.scheme == "https" && uri.host == base.host) return uri
            }
        }
        throw TrackUnavailable()
    }

    fun lyrics(mid: String): TrackLyrics {
        val response = get("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg",
            mapOf("songmid" to mid, "format" to "json", "nobase64" to "1", "g_tk" to "5381"))
        return TrackLyrics(decodeLyric(response.optString("lyric")), decodeLyric(response.optString("trans")), "", "")
    }

    private fun decodeLyric(value: String): String =
        runCatching { String(Base64.getDecoder().decode(value), Charsets.UTF_8) }.getOrDefault(value)

    private fun parseHttps(raw: String): URI? =
        runCatching { URI(raw) }.getOrNull()?.takeIf { it.scheme.equals("https", true) && it.host != null }

    private fun get(endpoint: String, parameters: Map<String, String>): JSONObject {
        val query = parameters.entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val connection = URI("$endpoint?$query").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 QQMusic/9.0.5")
            connection.setRequestProperty("Referer", PLAYER)
            connection.setRequestProperty("Cookie", "uin=0; qqmusic_fromtag=66")
            if (connection.responseCode != 200) throw IOException("QQ 音乐请求失败（HTTP ${connection.responseCode}）")
            val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            val response = JSONObject(raw.substringAfter('{').substringBeforeLast('}').let { "{$it}" })
            if (response.optInt("code") != 0) throw IOException("QQ 音乐当前不可用（${response.optInt("code")}）")
            return response
        } finally {
            connection.disconnect()
        }
    }
}

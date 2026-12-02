package org.feoearth.coda

import org.json.JSONObject

internal enum class ListeningPeriod { Recent, Week, Overall }

internal data class ListeningEntry(val track: Track, val count: Int? = null, val playedAtMillis: Long? = null)

internal data class ListeningStatistics(
    val level: Int?, val songs: Int?, val follows: Int?, val followers: Int?, val playlists: Int?,
)

internal object NeteaseListening {
    fun entries(period: ListeningPeriod, uid: Long, cookies: Map<String, String>): List<ListeningEntry> {
        return if (period == ListeningPeriod.Recent) {
            val result = Netease.request("/play-record/song/list", JSONObject().put("limit", 100), cookies)
            recent(result)
        } else {
            val week = period == ListeningPeriod.Week
            val result = Netease.request("/v1/play/record",
                JSONObject().put("uid", uid).put("type", if (week) 1 else 0), cookies)
            rank(result, week)
        }
    }

    fun stats(uid: Long, cookies: Map<String, String>): ListeningStatistics {
        val result = Netease.request("/v1/user/detail/$uid", JSONObject(), cookies)
        val profile = result.optJSONObject("profile")
        return ListeningStatistics(result.nonNegative("level"), result.nonNegative("listenSongs"),
            profile?.nonNegative("follows"), profile?.nonNegative("followeds"), profile?.nonNegative("playlistCount"))
    }

    internal fun recent(response: JSONObject): List<ListeningEntry> =
        response.optJSONObject("data")?.optJSONArray("list").objects().mapNotNull { row ->
            val song = row.optJSONObject("data")?.takeIf { it.optLong("id") > 0 } ?: return@mapNotNull null
            val raw = row.optDouble("playTime").takeIf { it.isFinite() && it > 0 }
            val time = raw?.let { (if (it > 10_000_000_000.0) it else it * 1_000).toLong() }
            ListeningEntry(Track.fromNetease(song), playedAtMillis = time)
        }.sortedByDescending { it.playedAtMillis }

    internal fun rank(response: JSONObject, week: Boolean): List<ListeningEntry> =
        response.optJSONArray(if (week) "weekData" else "allData").objects().mapNotNull { row ->
            val song = row.optJSONObject("song")?.takeIf { it.optLong("id") > 0 } ?: return@mapNotNull null
            ListeningEntry(Track.fromNetease(song), count = row.nonNegative("playCount"))
        }.distinctBy { it.track.id }

    private fun JSONObject.nonNegative(key: String) = optInt(key, -1).takeIf { it >= 0 }
}

package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class SongComment(
    val id: String, val author: String, val content: String, val likes: Int,
    val liked: Boolean = false, val owner: Long? = null,
)

internal data class CommentsPage(val rows: List<SongComment>, val next: String?)

internal object SongComments {
    fun read(track: Track, hot: Boolean, cursor: String?): CommentsPage {
        val id = track.id.substringAfter(':', track.id)
        return when {
            track.id.startsWith("qq:") ->
                QQMusic.comments(track.providerSongID ?: throw IOException("此歌曲缺少 QQ 评论编号"), hot, cursor)
            track.id.startsWith("kugou:") ->
                Kugou.comments(track.providerSongID ?: track.mediaMid, id, cursor)
            track.id.startsWith("bodian:") -> Bodian.comments(id, hot, cursor)
            track.id.startsWith("qishui:") -> Qishui.comments(id, hot, cursor)
            else -> Netease.comments(id.toLongOrNull() ?: throw IOException("本地歌曲没有平台评论"), hot, cursor)
        }
    }
}

internal fun JSONArray?.objects(): List<JSONObject> = this?.let { array ->
    (0 until array.length()).mapNotNull(array::optJSONObject)
}.orEmpty()

internal fun JSONObject.string(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    if (isNull(key)) null else optString(key).trim().takeIf(String::isNotEmpty)
}

internal fun commentRow(
    id: String?, author: String?, content: String?, likes: Int, liked: Boolean = false, owner: Long? = null,
): SongComment? {
    val text = content?.trim()?.takeIf(String::isNotEmpty)?.take(3000) ?: return null
    return SongComment(id?.takeIf(String::isNotBlank) ?: text.hashCode().toString(),
        author?.trim()?.takeIf(String::isNotBlank)?.take(100) ?: "音乐用户", text, likes.coerceAtLeast(0), liked, owner)
}

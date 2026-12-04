package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

internal enum class SongCommentSort(val title: String) {
    Hot("热门"), Latest("最新"),
}

internal data class SongComment(
    val id: String,
    val user: Author,
    val content: String,
    val time: Long?,
    val likedCount: Int,
    val liked: Boolean,
    val beReplied: List<Reply>,
) {
    data class Author(val userId: String? = null, val nickname: String, val avatarUrl: String? = null)
    data class Reply(val user: Author?, val content: String?)
}

internal data class CommentsPage(val rows: List<SongComment>, val next: String?, val total: Int? = null)

internal object SongComments {
    fun read(track: Track, sort: SongCommentSort, cursor: String?, cookies: Map<String, String>): CommentsPage {
        val id = track.id.substringAfter(':', track.id)
        val hot = sort == SongCommentSort.Hot
        return when (track.playbackProvider) {
            MusicProvider.QQ -> {
                val songId = track.providerSongID?.toLongOrNull()?.takeIf { it > 0 } ?: QQPlayback.lookupSongId(id)
                    ?: throw IOException("此歌曲缺少 QQ 评论编号")
                QQMusic.comments(songId.toString(), hot, cursor)
            }
            MusicProvider.Kugou -> Kugou.comments(track.providerSongID ?: track.mediaMid, id, cursor)
            MusicProvider.Bodian -> Bodian.comments(id, hot, cursor)
            MusicProvider.Qishui -> Qishui.comments(id, hot, cursor, cookies)
            MusicProvider.Netease -> Netease.comments(id.toLong(), hot, cursor, cookies)
            null -> throw IOException("本地歌曲没有平台评论")
        }
    }
}

internal data class NeteaseCommentCursor(val offset: Int, val beforeTime: Long = 0) {
    fun encode(): String = "$offset/$beforeTime"

    companion object {
        fun decode(value: String?): NeteaseCommentCursor = NeteaseCommentCursor(
            value?.substringBefore('/')?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            value?.substringAfter('/', "")?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
        )
    }
}

internal fun JSONArray?.objects(): List<JSONObject> = this?.let { array ->
    (0 until array.length()).mapNotNull(array::optJSONObject)
}.orEmpty()

internal fun JSONObject.string(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    if (isNull(key)) null else optString(key).trim().takeIf(String::isNotEmpty)
}

internal fun JSONObject.commentCount(vararg keys: String): Int? =
    string(*keys)?.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt()

internal fun JSONObject.commentFlag(vararg keys: String): Boolean? = keys.firstNotNullOfOrNull { key ->
    when (string(key)?.lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> null
    }
}

internal fun commentAvatar(raw: String?): String? {
    val address = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val secure = when {
        address.startsWith("//") -> "https:$address"
        address.startsWith("http://", ignoreCase = true) -> "https://" + address.substring(7)
        else -> address
    }
    return runCatching { URI(secure.replace("{size}", "%7Bsize%7D")) }.getOrNull()
        ?.takeIf { it.scheme.equals("https", ignoreCase = true) && it.host != null && it.userInfo == null }
        ?.toASCIIString()
}

private val kugouAvatarSize = Regex("/(stdmusic|softhead|custom)/[0-9]+/")
private val qqImageSize = Regex("(T00[12])R[0-9]+x[0-9]+(M000)")

internal fun commentAvatarThumbnail(url: String): String {
    val image = url.toHttpUrlOrNull() ?: return url
    val path = when {
        image.host == "kugou.com" || image.host.endsWith(".kugou.com") ->
            kugouAvatarSize.replaceFirst(image.encodedPath, "/${'$'}1/96/").replace("%7Bsize%7D", "96", ignoreCase = true)
        image.host == "y.gtimg.cn" || image.host.endsWith(".qpic.cn") ->
            qqImageSize.replaceFirst(image.encodedPath, "${'$'}1${'$'}2")
        else -> return coverUrl(url, 96)
    }
    return image.newBuilder().encodedPath(path).build().toString()
}

// Provider timestamps arrive as epoch seconds, epoch milliseconds or local dates.
internal fun commentTime(value: String?): Long? {
    val text = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    text.toDoubleOrNull()?.let { raw ->
        if (!raw.isFinite() || raw <= 0) return null
        val millis = if (raw < 10_000_000_000) raw * 1_000 else raw
        return millis.toLong().takeIf { it in 1..253_402_300_799_999 }
    }
    val inChina = ZoneId.of("Asia/Shanghai")
    return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(text.replace(' ', 'T')).atZone(inChina).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDate.parse(text).atStartOfDay(inChina).toInstant().toEpochMilli() }.getOrNull()
}

internal fun commentAuthor(userId: String?, nickname: String?, avatarUrl: String? = null): SongComment.Author? {
    val id = userId?.takeIf { it != "0" && it.isNotBlank() }
    val name = nickname?.trim().orEmpty()
    val avatar = commentAvatar(avatarUrl)
    if (id == null && name.isEmpty() && avatar == null) return null
    return SongComment.Author(id, name, avatar)
}

internal fun JSONObject.commentReplies(
    vararg fields: String, user: (JSONObject) -> SongComment.Author?,
): List<SongComment.Reply> = fields.firstNotNullOfOrNull { key ->
    optJSONArray(key)?.objects() ?: optJSONObject(key)?.let(::listOf)
}.orEmpty().map { row ->
    val content = listOf("content", "comment_content", "commentContent", "commentcontent", "text")
        .firstNotNullOfOrNull { row.opt(it) as? String }
    SongComment.Reply(user(row), content)
}

internal fun commentRow(
    id: String?, user: SongComment.Author?, content: String?, likes: Int,
    liked: Boolean = false, time: Long? = null, replies: List<SongComment.Reply> = emptyList(), fallbackName: String,
): SongComment? {
    val text = content?.takeIf(String::isNotBlank) ?: return null
    val key = id?.takeIf(String::isNotBlank) ?: "missing:${listOf(user, text, time).hashCode()}"
    val author = user?.copy(nickname = user.nickname.ifBlank { fallbackName }) ?: SongComment.Author(nickname = fallbackName)
    return SongComment(key, author, text, time, likes.coerceAtLeast(0), liked, replies)
}

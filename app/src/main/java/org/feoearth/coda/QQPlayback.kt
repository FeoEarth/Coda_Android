// SPDX-License-Identifier: AGPL-3.0-or-later
// Vkey, CDN validation and cache lifetimes adapted from Coda v0.1.4's QQMusicAPI.
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.concurrent.FutureTask

internal object QQPlayback {
    private data class Tier(val prefix: String, val ext: String, val field: String, val quality: AudioQuality)
    private val standard = Tier("M500", "mp3", "size_128mp3", AudioQuality.Standard)
    private val aac = Tier("C400", "m4a", "size_96aac", AudioQuality.Standard)
    private val higher = Tier("O600", "ogg", "size_192ogg", AudioQuality.Higher)
    private val extra = Tier("M800", "mp3", "size_320mp3", AudioQuality.Extra)
    private val lossless = Tier("F000", "flac", "size_flac", AudioQuality.Lossless)
    private val hires = Tier("RS01", "flac", "size_hires", AudioQuality.HiRes)
    private val tiers = listOf(hires, lossless, extra, higher, standard, aac)
    private val guid = (1_000_000_000L..9_999_999_999L).random().toString()
    private val midPattern = Regex("[A-Za-z0-9]{1,32}")
    private val cdns = listOf("https://isure.stream.qqmusic.qq.com/", "https://dl.stream.qqmusic.qq.com/",
        "https://ws.stream.qqmusic.qq.com/", "https://streamoc.music.tc.qq.com/")
    private enum class LoginReply { Ignored, Expired }
    private data class Answer(val audio: OfficialAudio? = null, val refused: Boolean = false, val login: LoginReply? = null)
    private data class Detail(val mid: String?, val id: Long?, val duration: Long, val file: JSONObject?)
    private class Memory<K, V>(private val max: Int) {
        private data class Entry<V>(val value: V, val until: Long)
        private val values = LinkedHashMap<K, Entry<V>>(16, .75f, true)
        private val loading = mutableMapOf<K, FutureTask<V>>()

        fun get(key: K, ttl: (V) -> Long, load: () -> V): V {
            val (task, owns) = synchronized(this) {
                values[key]?.takeIf { it.until > System.nanoTime() }?.let { return it.value }
                val pending = loading[key]
                if (pending != null) pending to false
                else FutureTask(load).also { loading[key] = it } to true
            }
            if (owns) task.run()
            try {
                val result = task.get()
                if (owns) synchronized(this) {
                    val duration = ttl(result)
                    if (duration > 0 && loading[key] === task) {
                        values[key] = Entry(result, System.nanoTime() + duration * 1_000_000)
                        while (values.size > max) values.remove(values.keys.first())
                    }
                }
                return result
            } catch (error: java.util.concurrent.ExecutionException) {
                throw error.cause ?: error
            } finally {
                if (owns) synchronized(this) { loading.remove(key, task) }
            }
        }

        @Synchronized
        fun clear() {
            values.clear()
            loading.clear()
        }
    }

    private val details = Memory<String, Detail?>(150)
    private val addresses = Memory<String, Answer>(300)
    private val validity = Memory<QQCredential, AccountValidity>(20)
    @Volatile private var preferredHost: Pair<String, Long>? = null

    fun clear() {
        addresses.clear()
        preferredHost = null
    }

    fun lookupSongId(mid: String): Long? = detail(mid, QQMusic.credentials)?.id

    fun resolve(mid: String, mediaMid: String?, quality: AudioQuality, highest: Boolean = false, rejected: RejectedAudio = RejectedAudio()): OfficialAudio {
        val account = QQMusic.credentials
        val first = resolveOnce(mid, mediaMid, quality, highest, account, rejected)
        first.audio?.let { return it }
        val login = first.login
        if (login != null) {
            val credential = QQCredential.parse(account)
            val status = if (login == LoginReply.Expired) AccountValidity.Expired else credential?.let { auth ->
                validity.get(auth, { if (it == AccountValidity.Unknown) 15_000 else 60_000 }) { AccountMembership.qqValidity(auth) }
            }
            if (status == AccountValidity.Expired) {
                if (QQMusic.credentials == account && QQMusic.renewSession(force = true)) {
                    resolveOnce(mid, mediaMid, quality, highest, QQMusic.credentials, rejected).audio?.let { return it }
                }
                throw TrackUnavailable("QQ 音乐登录已过期，请重新扫码登录")
            }
            if (status == AccountValidity.Valid) throw TrackUnavailable("当前 QQ 音乐账号无权播放这首歌")
        }
        throw TrackUnavailable()
    }

    private fun resolveOnce(
        mid: String, mediaMid: String?, quality: AudioQuality, highest: Boolean,
        session: Map<String, String>, rejected: RejectedAudio,
    ): Answer {
        if (!midPattern.matches(mid)) throw TrackUnavailable()
        val detail = detail(mid, session)
        val media = mediaMid?.takeIf(midPattern::matches) ?: detail?.mid ?: mid
        val order = AudioQualityPolicy.order(MusicProvider.QQ, quality, highest)
        val candidates = AudioCandidates(order, rejected)
        var errors = 0
        var login: LoginReply? = null
        for (tier in tiers) {
            if (tier.quality !in order || tier.prefix in rejected.variants) continue
            checkAudioRequest()
            checkSession(session)
            if (detail?.file?.has(tier.field) == true && detail.file.optLong(tier.field) <= 0) continue
            val result = candidates.tryResource {
                try {
                    val answer = answer(mid, media, tier, session, detail)
                    if (login == null || answer.login == LoginReply.Expired) login = answer.login
                    answer.audio
                } catch (error: IOException) {
                    errors++
                    throw error
                }
            }
            candidates.offer(result, fallback = tier.quality == AudioQuality.Standard)
            if (candidates.canStop(tier.quality) || errors >= 2) break
        }
        checkSession(session)
        return try {
            Answer(candidates.result())
        } catch (error: IOException) {
            if (login == null && error !is TrackUnavailable) throw error
            Answer(login = login)
        }
    }

    fun options(track: Track): List<DetectedQuality> {
        val mid = track.id.removePrefix("qq:")
        var account = QQMusic.credentials
        for (attempt in 0..1) {
            val detail = detail(mid, account)
            val media = track.mediaMid?.takeIf(midPattern::matches) ?: detail?.mid ?: mid
            val resources = mutableListOf<OfficialAudio>()
            var expired = false
            var answered = false
            var lastError: IOException? = null
            for (tier in tiers) {
                checkAudioRequest()
                checkSession(account)
                if (detail?.file?.has(tier.field) == true && detail.file.optLong(tier.field) <= 0) continue
                try {
                    val reply = answer(mid, media, tier, account, detail)
                    if (reply.login == LoginReply.Expired) {
                        expired = true
                        break
                    }
                    answered = true
                    reply.audio?.let(resources::add)
                } catch (error: IOException) {
                    lastError = error
                }
            }
            checkSession(account)
            if (attempt == 0 && expired && QQMusic.credentials == account && QQMusic.renewSession(force = true)) {
                account = QQMusic.credentials
                continue
            }
            if (!answered) lastError?.let { throw it }
            return resources.qualityOptions()
        }
        return emptyList()
    }

    private fun checkSession(expected: Map<String, String>) {
        if (QQCredential.parse(QQMusic.credentials) != QQCredential.parse(expected)) throw IOException("QQ 音乐账号已切换")
    }

    private fun detail(mid: String, session: Map<String, String>): Detail? {
        if (!midPattern.matches(mid)) return null
        return details.get((session["uin"] ?: "0") + "|" + mid, { if (it == null) 0 else 30 * 60_000 }) {
            runCatching {
                val data = QQMusic.musicu("songinfo", "music.pf_song_detail_svr", "get_song_detail_yqq",
                    JSONObject().put("song_mid", mid), JSONObject().put("ct", 24).put("cv", 0).put("uin", session["uin"] ?: "0"),
                    cookieHeader = QQMusic.cookie(session)).optJSONObject("track_info") ?: return@runCatching null
                val file = data.optJSONObject("file")
                Detail(file?.string("media_mid")?.takeIf(midPattern::matches), data.string("id", "songid")?.toLongOrNull(),
                    data.optLong("interval"), file)
            }.getOrNull()
        }
    }

    private fun answer(mid: String, media: String, tier: Tier, session: Map<String, String>, detail: Detail?): Answer {
        val account = QQCredential.parse(session)
        val fingerprint = account?.key?.let { key ->
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        }.orEmpty()
        val cacheKey = listOf(account?.id ?: "0", fingerprint, mid, media, tier.prefix).joinToString("|")
        return addresses.get(cacheKey, {
            when {
                it.audio?.verified == true -> 10 * 60_000
                it.refused -> 60_000
                else -> 0
            }
        }) { fetch(mid, media, tier, session, account, detail) }
    }

    private fun fetch(mid: String, media: String, tier: Tier, session: Map<String, String>, account: QQCredential?, detail: Detail?): Answer {
        val fileNames = listOf(mid + media, media, mid + mid, mid).map { tier.prefix + it + "." + tier.ext }.distinct()
        val uin = account?.id ?: "0"
        val comm = JSONObject().put("uin", uin.toLongOrNull() ?: 0).put("format", "json")
            .put("ct", if (account == null) 24 else 19).put("cv", 0).put("g_tk", QQLogin.hash5381(account?.key.orEmpty()))
        account?.let { comm.put("authst", it.key) }
        val params = JSONObject().put("filename", JSONArray(fileNames)).put("guid", guid)
            .put("songmid", JSONArray(List(fileNames.size) { mid })).put("songtype", JSONArray(List(fileNames.size) { 0 }))
            .put("uin", uin).put("loginflag", if (account == null) 0 else 1).put("platform", "20")
        val request = JSONObject().put("comm", comm).put("req", JSONObject().put("module", "CDN.SrfCdnDispatchServer")
            .put("method", "GetCdnDispatch").put("param", JSONObject().put("guid", guid).put("calltype", 0).put("userip", "")))
            .put("req_0", JSONObject().put("module", "vkey.GetVkeyServer").put("method", "CgiGetVkey").put("param", params))
        val payload = try {
            QQMusic.get("https://u.y.qq.com/cgi-bin/musicu.fcg", mapOf("format" to "json", "data" to request.toString()),
                QQMusic.cookie(session), "https://y.qq.com/", desktop = true)
        } catch (error: QQServiceError) {
            if (QQServiceError.isExpired(error.code)) return Answer(login = LoginReply.Expired.takeIf { account != null })
            throw error
        }
        val result = payload.optJSONObject("req_0") ?: throw IOException("QQ 音乐播放地址响应不完整")
        val status = result.optInt("code")
        if (status != 0) return Answer(refused = true, login = LoginReply.Expired.takeIf { account != null && QQServiceError.isExpired(status) })
        val data = result.optJSONObject("data") ?: throw IOException("QQ 音乐播放地址缺少数据")
        val urls = data.optJSONArray("midurlinfo") ?: throw IOException("QQ 音乐播放地址缺少音频项")
        val hosts = (data.optJSONArray("sip")?.let { list -> List(list.length()) { list.optString(it) } }.orEmpty() + cdns)
            .mapNotNull(::secureBase).distinct()
        val candidates = urls.objects().mapNotNull { it.string("purl") }.flatMap { address ->
            if (address.startsWith("http")) listOfNotNull(secure(address))
            else if (address.contains("://") || address.startsWith("//")) emptyList()
            else hosts.mapNotNull { base -> runCatching { base.resolve(address.trimStart('/')) }.getOrNull()?.takeIf { it.host == base.host } }
        }.distinct()
        if (candidates.isEmpty()) {
            val echoed = data.string("uin")
            return Answer(refused = true, login = LoginReply.Ignored.takeIf { account != null && (echoed == null || echoed == "0") })
        }
        val size = detail?.file?.optLong(tier.field)?.takeIf { it > 0 }
        val duration = detail?.duration?.takeIf { it > 0 }
        val bitrate = if (size != null && duration != null) (size.toDouble() * 8 / duration).toInt() else null
        val remembered = preferredHost?.takeIf { it.second > System.nanoTime() }?.first
        val first = candidates.filter { it.host == remembered }
        val firstResult = OfficialAudioProbe.race(first, "https://y.qq.com/", bitrate, (duration ?: 0L) * 1000, tier.quality)
        val tested = if (firstResult.response?.tier == tier.quality) firstResult else {
            val other = OfficialAudioProbe.race(candidates - first.toSet(), "https://y.qq.com/", bitrate, (duration ?: 0L) * 1000, tier.quality)
            if (other.response?.tier == tier.quality || firstResult.candidate == null) other else firstResult
        }
        val chosen = tested.candidate
        if (chosen != null) {
            preferredHost = chosen.host to (System.nanoTime() + 30 * 60_000_000_000L)
            val verified = tested.response
            return Answer(OfficialAudio(chosen, verified?.tier, verified?.length ?: size, verified?.bitrate,
                chosen.path.substringAfterLast('/'), tierCode = tier.prefix, estimatedBitrate = verified?.estimated == true,
                specification = verified?.specification))
        }
        val refusedFiles = firstResult.refused + tested.refused
        val fallback = candidates.firstOrNull { it.path.substringAfterLast('/') !in refusedFiles }
        return if (fallback == null) Answer(refused = true) else
            Answer(OfficialAudio(fallback, null, size, null,
                fallback.path.substringAfterLast('/'), verified = false, tierCode = tier.prefix))
    }

    private fun secureBase(value: String): URI? {
        val base = value.trim().trimEnd('/')
        if (base.isBlank()) return null
        return secure((if (base.startsWith("http")) base else "https://$base") + "/")
    }

    private fun secure(raw: String): URI? = runCatching { URI(raw.replaceFirst("http://", "https://")) }.getOrNull()
        ?.takeIf { it.scheme == "https" && it.host != null && it.userInfo == null }
}

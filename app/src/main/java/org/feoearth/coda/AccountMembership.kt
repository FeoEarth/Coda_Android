package org.feoearth.coda

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class AccountValidity(val title: String) { Checking("检查中"), Valid("登录有效"), Expired("登录已失效"), Unknown("状态未知") }

internal data class MusicAccountStatus(val validity: AccountValidity, val membership: String? = null)

internal object AccountMembership {
    fun status(item: SavedMusicAccount, cookies: Map<String, String>): MusicAccountStatus {
        var qishuiProfile: Map<String, String>? = null
        val validity = try {
            when (item.provider) {
                MusicProvider.Netease -> if (Netease.account(cookies)?.id?.toString() == item.id) AccountValidity.Valid else AccountValidity.Expired
                MusicProvider.QQ -> QQCredential.parse(cookies)?.takeIf { it.id == item.id }?.let(::qqValidity) ?: AccountValidity.Expired
                MusicProvider.Kugou -> Kugou.accountValidity(cookies)
                MusicProvider.Bodian -> Bodian.accountValidity(cookies)
                MusicProvider.Qishui -> {
                    val profile = Qishui.profile(cookies)
                    qishuiProfile = profile
                    if (profile["userid"] == item.id) AccountValidity.Valid else AccountValidity.Expired
                }
            }
        } catch (_: QishuiSessionExpired) {
            AccountValidity.Expired
        } catch (_: Exception) {
            AccountValidity.Unknown
        }
        val membership = if (validity == AccountValidity.Expired) null else runCatching {
            when (item.provider) {
                MusicProvider.Netease -> netease(item.id.toLong(), cookies)
                MusicProvider.QQ -> qq(cookies)
                MusicProvider.Qishui -> when (qishuiProfile?.get("is_vip")?.lowercase()) {
                    "1", "true" -> "汽水 VIP"
                    "0", "false" -> "非会员"
                    else -> null
                }
                else -> null
            }
        }.getOrNull()
        return MusicAccountStatus(validity, membership)
    }

    fun qqValidity(credential: QQCredential): AccountValidity = try {
        QQCollectionTransport.call("music.individuation.ListenReportSvr", "GetRank",
            JSONObject(mapOf("type" to 1, "uin" to "", "version" to "v2", "token" to "")), credential)
        AccountValidity.Valid
    } catch (error: QQServiceError) {
        if (QQServiceError.isExpired(error.code)) AccountValidity.Expired else AccountValidity.Unknown
    } catch (_: Exception) {
        AccountValidity.Unknown
    }

    fun netease(userId: Long, cookies: Map<String, String>): String =
        neteaseStatus(Netease.request("/music-vip-membership/client/vip/info", JSONObject().put("userId", userId.toString()), cookies))

    fun qq(cookies: Map<String, String>): String {
        val auth = QQCredential.parse(cookies) ?: return "会员状态未知"
        val data = QQMusic.musicu("req_0", "VipLogin.VipLoginInter", "vip_login_base", JSONObject(),
            JSONObject().put("ct", 24).put("cv", 0).put("uin", auth.albumOwner).put("format", "json"), cookieHeader = auth.cookie)
        return qqStatus(data)
    }

    fun neteaseStatus(payload: JSONObject, now: Long = System.currentTimeMillis()): String {
        if (payload.optInt("code", -1) != 200) return "会员状态未知"
        val data = payload.optJSONObject("data") ?: return "会员状态未知"
        val products = listOf("redplus" to "黑胶SVIP", "associator" to "黑胶VIP", "musicPackage" to "音乐包")
        var recognized = false
        for ((key, label) in products) {
            val end = expiry(data.optJSONObject(key)?.string("expireTime")) ?: continue
            recognized = true
            if (end > now) return label
        }
        return if (recognized) "非会员" else "会员状态未知"
    }

    fun qqStatus(payload: JSONObject, now: Long = System.currentTimeMillis()): String {
        val identity = payload.optJSONObject("identity") ?: return "会员状态未知"
        fun active(flag: String, end: String) = identity.optInt(flag) > 0 && (expiry(identity.string(end))?.let { it > now } ?: true)
        return when {
            active("HugeVip", "HugeVipEnd") -> "超级会员"
            active("LMFlag", "LMEnd") || active("svip", "overdate") -> "豪华绿钻"
            active("vip", "overdate") -> "绿钻"
            listOf("HugeVip", "LMFlag", "svip", "vip").any { identity.string(it)?.toIntOrNull() != null } -> "非会员"
            else -> "会员状态未知"
        }
    }

    private fun expiry(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val number = text.toLongOrNull()
        if (number != null && text.length != 8) return if (number > 100_000_000_000) number else number * 1000
        val timezone = ZoneId.of("Asia/Shanghai")
        return runCatching {
            when (text.length) {
                8 -> LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay(timezone).toInstant().toEpochMilli()
                10 -> LocalDate.parse(text).atStartOfDay(timezone).toInstant().toEpochMilli()
                else -> LocalDateTime.parse(text, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).atZone(timezone).toInstant().toEpochMilli()
            }
        }.getOrNull()
    }
}

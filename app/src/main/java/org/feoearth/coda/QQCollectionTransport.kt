// Authenticated transport adapted from Coda v0.1.4. See ThirdPartyNotices/QQMusicProtocolReferences.md.
package org.feoearth.coda

import android.content.Context
import android.content.SharedPreferences
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

internal class QQServiceError(val code: Int, method: String) : IOException(
    if (isExpired(code)) "QQ 音乐登录已过期，请重新扫码登录" else "QQ 音乐 $method 失败（$code）",
) {
    companion object {
        fun isExpired(code: Int) = code in setOf(1000, 4000, 104400, 104401)
    }
}

internal data class QQCredential(val id: String, val key: String, val loginType: Int, val encryptedId: String) {
    val cookie get() = "uin=$id; qqmusic_uin=$id; qm_keyst=$key; qqmusic_key=$key"
    val albumOwner: Any get() = id.toLongOrNull()?.takeIf { it <= 9_007_199_254_740_991L } ?: id

    companion object {
        fun parse(values: Map<String, String>): QQCredential? {
            val id = listOf("str_musicid", "qqmusic_uin", "uin", "wxuin", "pt2gguin").firstNotNullOfOrNull { field ->
                values[field]?.trim()?.removePrefix("o")?.trimStart('0')?.takeIf { it.matches(Regex("[1-9][0-9]{0,18}")) }
            } ?: return null
            val key = listOf("musickey", "qqmusic_key", "qm_keyst", "music_key", "wxskey", "wx_skey")
                .firstNotNullOfOrNull { values[it]?.takeIf(::qqCookieValue) } ?: return null
            val wechat = !values["wxuin"].isNullOrBlank() || !values["wxopenid"].isNullOrBlank() || values["login_type"] == "2"
            val type = (values["music_login_type"] ?: values["tmeLoginType"])?.toIntOrNull() ?: if (wechat) 1 else 2
            return QQCredential(id, key, type, (values["encryptUin"] ?: values["encrypt_uin"]).orEmpty())
        }
    }
}

internal fun qqCookieValue(value: String) = value.length in 1..4096 &&
    value.all { it.code in 33..126 && it !in ";,\"" }

internal fun qqLoginCredentials(data: JSONObject, loginType: Int, nickname: String? = null): Map<String, String> {
    val id = data.string("str_musicid", "musicid")?.takeIf { it.matches(Regex("[1-9][0-9]{0,19}")) }
        ?: throw IOException("QQ 音乐未返回账号")
    val key = data.string("musickey")?.takeIf(::qqCookieValue) ?: throw IOException("QQ 音乐未返回凭证")
    val type = data.optInt("loginType", loginType)
    return buildMap {
        put("uin", id)
        put("str_musicid", id)
        put("qqmusic_key", key)
        put("qm_keyst", key)
        put("musickey", key)
        put("music_login_type", type.toString())
        put("nickname", data.string("nick") ?: nickname?.takeIf(String::isNotBlank) ?: "QQ 音乐用户")
        data.string("logo")?.replaceFirst("http://", "https://")?.takeIf { it.startsWith("https://") }?.let { put("avatar", it) }
        for (field in listOf("encryptUin", "openid", "unionid", "refresh_token", "refresh_key",
            "musickeyCreateTime", "keyExpiresIn", "logo", "nick")) data.string(field)?.let { put(field, it) }
        if (type == 1) {
            put("wxuin", "o$id")
            data.string("openid")?.let { put("wxopenid", it) }
        }
    }
}

internal object QQCollectionTransport {
    private const val AGENT = "QQMusic 14090008(android 10)"
    private val jsonType = "application/json".toMediaType()
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(25, TimeUnit.SECONDS).build()
    private val lock = Any()
    private var preferences: SharedPreferences? = null
    private var device: JSONObject? = null

    fun configure(context: Context) = synchronized(lock) {
        if (preferences == null) preferences = context.applicationContext.getSharedPreferences("qq.collection-device.v1", Context.MODE_PRIVATE)
    }

    fun call(module: String, method: String, params: JSONObject, credential: QQCredential?, overrides: JSONObject? = null): JSONObject =
        rpc(readyDevice(), module, method, params, credential, overrides)

    fun login(method: String, params: JSONObject, comm: JSONObject? = null, credential: QQCredential? = null): JSONObject =
        call("music.login.LoginServer", method, params, credential, comm)

    fun artist(method: String, params: JSONObject, credential: QQCredential): JSONObject {
        val uid = if (credential.id.length < 14) credential.id.toLongOrNull() ?: 0 else credential.id
        val comm = JSONObject(mapOf("cv" to 4747474, "ct" to 24, "format" to "json", "inCharset" to "utf-8",
            "outCharset" to "utf-8", "notice" to 0, "platform" to "yqq.json", "needNewCode" to 1, "uin" to uid,
            "g_tk" to 5381, "g_tk_new_20200303" to QQLogin.hash5381(credential.key)))
        val body = envelope("Concern.ConcernSystemServer", method, params, comm).toString().toByteArray()
        val key = byteArrayOf(-67, 48, 95, 16, -48, -1, 116, -74, -17, 84, -38, -72, 53, -75, -31, -49)
        val iv = ByteArray(12).also(java.security.SecureRandom()::nextBytes)
        val encrypted = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        }.doFinal(body)
        val request = Request.Builder().url("https://u6.y.qq.com/cgi-bin/musics.fcg?_=" + System.currentTimeMillis() +
            "&encoding=ag-1&sign=" + signature(body))
            .header("Accept", "application/octet-stream")
            .header("Origin", "https://y.qq.com").header("Referer", "https://y.qq.com/")
            .header("Cookie", credential.cookie)
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .post(Base64.getEncoder().encode(iv + encrypted).toRequestBody("text/plain".toMediaType())).build()
        val bytes = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("QQ 音乐歌手请求失败（HTTP " + response.code + "）")
            response.body?.bytes() ?: throw IOException("QQ 音乐歌手响应为空")
        }
        val mask = intArrayOf(122, 63, 140, 29, 94, 155, 47, 10, 108, 77, 126, 139, 31, 58, 92, 157, 14, 43, 111, 74, 129)
        for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor mask[i % mask.size]).toByte()
        return unpack(JSONObject(bytes.toString(Charsets.UTF_8)), method)
    }

    private fun signature(body: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(body)
        val hex = hex(digest)
        val head = intArrayOf(23, 14, 6, 36, 16, 7, 19).map { hex[it] }.joinToString("")
        val tail = intArrayOf(16, 1, 32, 12, 19, 27, 8, 5).map { hex[it] }.joinToString("")
        val mask = intArrayOf(89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179)
        val mixed = ByteArray(digest.size) { (digest[it].toInt() xor mask[it]).toByte() }
        return "zzc" + head + Base64.getEncoder().encodeToString(mixed).filterNot { it in "/+=" }.lowercase(Locale.ROOT) + tail
    }

    private fun readyDevice(): JSONObject = synchronized(lock) {
        val state = device ?: preferences?.getString("device", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: newDevice()
        val now = Instant.now().epochSecond
        if (state.optLong("expiry") > now && state.string("sid") != null) {
            device = state
            return@synchronized JSONObject(state.toString())
        }
        device = state
        persistDevice(state)
        if (state.optLong("expiry") <= now) {
            try {
                fetchQimei(state, now)
            } catch (clock: QimeiClock) {
                fetchQimei(state, clock.time)
            }
            state.remove("sid")
        }
        val prefix = JSONObject().put("uid", state.optString("uid")).put("vkey", 0).put("caller", 0)
        val info = rpc(state, "music.getSession.session", "GetSession", prefix, null, null).optJSONObject("session")
        state.put("uid", info?.string("uid") ?: throw IOException("QQ 音乐缺少设备 UID"))
        state.put("sid", info.string("sid") ?: throw IOException("QQ 音乐缺少设备 SID"))
        persistDevice(state)
        JSONObject(state.toString())
    }

    private fun persistDevice(value: JSONObject) {
        preferences?.edit()?.putString("device", value.toString())?.apply()
    }

    private fun newDevice(): JSONObject {
        val imei = List(14) { (0..9).random() }
        val sum = imei.mapIndexed { index, digit -> if (index % 2 == 0) digit else (digit * 2 - if (digit >= 5) 9 else 0) }.sum()
        return JSONObject().put("openId", randomHex(32)).put("androidId", randomHex(16))
            .put("imei", imei.joinToString("") + ((10 - sum % 10) % 10))
            .put("rom", "xiaomi/iarim/sagit:10/eomam.200122.001/" + (1_000_000..9_999_999).random() + ":user/release-keys")
            .put("kernel", "Linux 5.4.0-54-generic-" + randomHex(8) + " (android-build@google.com)")
    }

    private fun rpc(state: JSONObject, module: String, method: String, params: JSONObject, credential: QQCredential?,
                    overrides: JSONObject?): JSONObject {
        val openId = state.getString("openId")
        val comm = JSONObject(mapOf("ct" to 11, "cv" to 14090008, "v" to 14090008, "chid" to "10003505",
            "tmeAppID" to "qqmusic", "QIMEI" to state.optString("q16"), "QIMEI36" to state.optString("q36"),
            "OpenUDID" to openId, "udid" to openId, "OpenUDID2" to openId, "aid" to state.getString("androidId"),
            "os_ver" to "10", "phonetype" to "MI 6", "devicelevel" to "29", "newdevicelevel" to "29", "rom" to state.getString("rom")))
        comm.put("uid", state.string("uid")).put("sid", state.string("sid"))
        val builder = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg").header("User-Agent", AGENT)
        if (credential != null) {
            comm.put("qq", credential.id).put("authst", credential.key).put("tmeLoginType", credential.loginType)
            builder.header("Cookie", credential.cookie)
        }
        overrides?.keys()?.forEach { comm.put(it, overrides.get(it)) }
        val body = envelope(module, method, params, comm).toString().toRequestBody(jsonType)
        return client.newCall(builder.post(body).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("QQ 音乐请求失败（HTTP " + response.code + "）")
            unpack(JSONObject(response.body?.string() ?: throw IOException("QQ 音乐响应为空")), method)
        }
    }

    private fun envelope(module: String, method: String, params: JSONObject, comm: JSONObject): JSONObject =
        JSONObject().put("comm", comm).put("req_0", JSONObject().put("module", module).put("method", method).put("param", params))

    internal fun unpack(json: JSONObject, method: String): JSONObject {
        fun checkCode(json: JSONObject, field: String) {
            val code = json.string(field)?.toIntOrNull() ?: throw IOException("QQ 音乐 $method 响应缺少状态")
            if (code != 0) throw QQServiceError(code, method)
        }
        checkCode(json, "code")
        val reply = json.optJSONObject("req_0") ?: throw IOException("QQ 音乐 $method 响应不完整")
        checkCode(reply, "code")
        if (reply.has("subcode")) checkCode(reply, "subcode")
        return reply.optJSONObject("data") ?: throw IOException("QQ 音乐 $method 响应缺少数据")
    }

    private class QimeiClock(val time: Long) : IOException()

    private fun fetchQimei(state: JSONObject, time: Long) {
        val appKey = "0AND0HD6FE4HY80F"
        val secret = randomHex(16).toByteArray()
        val nonce = randomHex(16)
        val extra = JSONObject().put("appKey", appKey).toString()
        val day = Instant.ofEpochSecond(time).toString().take(7) + "-01" + (100_000..999_999).random() + "." +
            (100_000_000..999_999_999).random()
        val dated = setOf(1, 2, 13, 14, 17, 18, 21, 22, 25, 26, 29, 30, 33, 34, 37, 38)
        val beacon = (1..40).joinToString("") { index ->
            val value = when {
                index == 3 -> "0000000000000000"
                index == 4 -> randomHex(16).replace('0', '1')
                index in dated -> day
                else -> (0 until 10_000).random().toString()
            }
            "k$index:$value;"
        }
        val uptime = Instant.ofEpochSecond(time - (0L..14_400L).random()).toString().replace('T', ' ').take(19)
        val reserved = JSONObject(mapOf("harmony" to "0", "clone" to "0", "containe" to "", "oz" to
            "UhYmelwouA+V2nPWbOvLTgN2/m8jwGB+yUB5v9tysQg=", "oo" to "Xecjt+9S1+f8Pz2VLSxgpw==", "kelong" to "0",
            "uptimes" to uptime, "multiUser" to "0", "bod" to "Xiaomi", "dv" to "sagit", "firstLevel" to "",
            "manufact" to "Xiaomi", "name" to "MI 6", "host" to "se.infra", "kernel" to state.getString("kernel")))
        val payload = JSONObject(mapOf("androidId" to state.getString("androidId"), "platformId" to 1, "appKey" to appKey,
            "appVersion" to "14.9.0.8", "beaconIdSrc" to beacon, "brand" to "Xiaomi", "channelId" to "10003505",
            "cid" to "", "imei" to state.getString("imei"), "imsi" to "", "mac" to "", "model" to "MI 6",
            "networkType" to "unknown", "oaid" to "", "osVersion" to "Android 10,level 29", "qimei" to "", "qimei36" to "",
            "sdkVersion" to "1.2.13.6", "targetSdkVersion" to "33", "audit" to "", "userId" to "{}",
            "packageId" to "com.tencent.qqmusic", "deviceType" to "Phone", "sdkName" to "", "reserved" to reserved.toString()))
        val wrapped = Base64.getEncoder().encodeToString(Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(BOOTSTRAP_KEY)))
            init(Cipher.ENCRYPT_MODE, key)
        }.doFinal(secret))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(secret))
        }
        val params = Base64.getEncoder().encodeToString(cipher.doFinal(payload.toString().toByteArray()))
        val requestBody = JSONObject().put("app", 0).put("os", 1).put("qimeiParams", JSONObject()
            .put("key", wrapped).put("params", params).put("time", time.toString()).put("nonce", nonce)
            .put("sign", md5(wrapped + params + (time * 1000) + nonce + "ZdJqM15EeO2zWc08" + extra)).put("extra", extra))
        val request = Request.Builder().url("https://api.tencentmusic.com/tme/trpc/proxy")
            .header("method", "GetQimei").header("service", "trpc.tme_datasvr.qimeiproxy.QimeiProxy")
            .header("appid", "qimei_qq_android").header("sign", md5("qimei_qq_androidpzAuCmaFAaFaHrdakPjLIEqKrGnSOOvH$time"))
            .header("User-Agent", "QQMusic").header("timestamp", time.toString())
            .post(requestBody.toString().toRequestBody(jsonType)).build()
        client.newCall(request).execute().use { reply ->
            val outer = runCatching { JSONObject(reply.body?.string().orEmpty()) }.getOrNull()
            val inner = outer?.optJSONObject("data") ?: outer?.string("data")?.let { runCatching { JSONObject(it) }.getOrNull() }
            val data = inner?.optJSONObject("data")
            val q16 = data?.string("q16")
            val q36 = data?.string("q36")
            if (!reply.isSuccessful || q16 == null || q36 == null) {
                val serverTime = reply.header("Date")?.let {
                    runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull()
                }
                if (serverTime != null && abs(serverTime - time) > 300) throw QimeiClock(serverTime)
                val code = inner?.string("code") ?: outer?.string("code") ?: reply.code.toString()
                throw IOException("QQ 音乐设备验证失败（$code）")
            }
            state.put("q16", q16).put("q36", q36).put("expiry", Instant.now().epochSecond + 86_400)
        }
    }

    private fun randomHex(size: Int) = (1..size).map { "0123456789abcdef".random() }.joinToString("")
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    private fun md5(value: String) = hex(MessageDigest.getInstance("MD5").digest(value.toByteArray()))

    private const val BOOTSTRAP_KEY = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDEIxgwoutfwoJxcGQeedgP7FG9qaIuS0qzfR8gWkrkTZKM2iWHn2ajQpBRZjMSoSf6+KJGvar2ORhBfpDXyVtZCKpqLQ+FLkpncClKVIrBwv6PHyUvuCb0rIarmgDnzkfQAqVufEtR64iazGDKatvJ9y6B9NMbHddGSAUmRTCrHQIDAQAB"
}

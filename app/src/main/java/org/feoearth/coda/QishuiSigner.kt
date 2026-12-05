// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda v0.1.5 QishuiPlayback.swift and libresoda signature.rs.
package org.feoearth.coda

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

internal class QishuiSignedClient(
    private val access: SignerAccess,
    private val accountNow: () -> Map<String, String>,
    private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(10, TimeUnit.SECONDS).build(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun search(entity: String, query: String, cursor: String): JSONObject {
        require(entity in setOf("track", "album", "artist", "playlist"))
        return request("/luna/pc/search/$entity", mapOf("q" to query, "cursor" to cursor, "count" to "20"))
    }

    fun request(path: String, parameters: Map<String, String> = emptyMap(),
        payload: JSONObject? = null, account: Map<String, String>? = null): JSONObject {
        require(path.startsWith("/luna/pc/") && path.matches(Regex("[/a-zA-Z0-9_-]+")))
        val accountId = account?.get("userid")
        val cookie = if (account == null) null else {
            val session = account["sessionid"]
            if (accountId.isNullOrBlank() || !Qishui.validToken(session)) throw TrackUnavailable("请登录汽水音乐")
            "sessionid=$session"
        }
        val grant = access.acquire(if (account == null) SignerPurpose.Search else SignerPurpose.Account, accountId)
        fun check() {
            checkAudioRequest()
            access.check(grant)
            if (account != null && qishuiSessionIdentity(accountNow()) != qishuiSessionIdentity(account)) throw SignerConfigurationChanged()
        }
        check()
        val time = clock()
        val params = sortedMapOf(
            "aid" to "386088", "app_name" to "luna_pc", "region" to "cn", "geo_region" to "cn", "os_region" to "cn",
            "sim_region" to "", "device_id" to "$time", "cdid" to "", "iid" to "${time + 1}",
            "version_name" to "3.3.0", "version_code" to "30030000", "channel" to "official", "build_mode" to "master",
            "network_carrier" to "", "ac" to "wifi", "tz_name" to "Asia/Shanghai", "resolution" to "",
            "device_platform" to "windows", "device_type" to "Windows", "os_version" to "Windows 11", "fp" to "$time",
        ).apply { putAll(parameters) }
        val url = "https://api.qishui.com$path".toHttpUrl().newBuilder()
        for ((name, value) in params) url.addQueryParameter(name, value)
        val headers = linkedMapOf("User-Agent" to "LunaPC/3.3.0(359450208)", "x-luna-background-type" to "foreground",
            "x-luna-is-background-req" to "0", "x-luna-is-local-user" to "1")
        if (cookie != null) headers["Cookie"] = cookie
        val method = if (payload == null) "GET" else "POST"
        val body = payload?.toString().orEmpty()
        if (payload != null) {
            headers["Content-Type"] = "application/json; charset=utf-8"
            headers["X-SS-STUB"] = MessageDigest.getInstance("MD5").digest(body.toByteArray())
                .joinToString("") { "%02X".format(Locale.ROOT, it.toInt() and 255) }
        }
        val signPayload = JSONObject().put("url", url.build().toString()).put("method", method)
            .put("body", body).put("headers", JSONObject(headers)).put("ts_ms", time)
        val signer = requireNotNull(signerEndpoint(grant.endpoint))
        val sign = Request.Builder().url(signer)
            .apply { grant.token?.let { header("Authorization", "Bearer $it") } }
            .post(signPayload.toString().toRequestBody(Json)).build()
        val signature = try {
            execute(sign, grant, ::check, signer = true)
        } catch (temporary: TemporarySignerFailure) {
            Thread.sleep(200)
            check()
            execute(sign, grant, ::check, signer = true)
        }
        if (!signature.optBoolean("ok", true)) throw SignerServiceFailure("汽水签名服务拒绝请求")
        for ((field, name) in listOf("ms_token" to "msToken", "a_bogus" to "a_bogus")) {
            signature.string(field)?.takeIf { it.length <= 8192 }?.let { url.addQueryParameter(name, it) }
        }
        for (name in listOf("x-helios", "x-medusa")) {
            val value = listOfNotNull(signature.optJSONObject("headers"), signature).firstNotNullOfOrNull { fields ->
                fields.keys().asSequence().firstOrNull { it.equals(name, true) }?.let { fields.string(it) }
            }?.takeIf { it.length <= 8192 && it.all { char -> char.code in 32..126 } }
                ?: throw SignerServiceFailure("汽水签名服务响应缺少必要签名")
            headers[name] = value
        }
        val request = Request.Builder().url(url.build()).apply {
            headers.forEach { (key, value) -> header(key, value) }
            if (payload != null) post(body.toRequestBody(Json))
        }.build()
        val result = execute(request, grant, ::check, signer = false)
        val code = result.optJSONObject("status_info")?.string("status_code") ?: result.string("status_code")
        if (account != null && code == "1000016") throw QishuiSessionExpired()
        if (code in setOf("401", "403", "30001", "30007")) throw TrackUnavailable("汽水服务拒绝请求，请检查登录和账号权益")
        if (code != null && code != "0") throw IOException("汽水服务请求失败（$code）")
        return result
    }

    private fun execute(request: Request, grant: SignerGrant, check: () -> Unit, signer: Boolean): JSONObject {
        check()
        val call = client.newCall(request)
        access.begin(grant, call)
        return try {
            call.execute().use { response ->
                check()
                if (signer && response.code in setOf(429, 502, 503, 504)) throw TemporarySignerFailure()
                if (signer && !response.isSuccessful) throw SignerServiceFailure("签名服务请求失败（HTTP ${response.code}）")
                if (!signer && response.code == 401 && grant.account != null) throw QishuiSessionExpired()
                if (response.code in setOf(401, 403)) throw TrackUnavailable("汽水服务拒绝请求，请检查登录和账号权益")
                if (!response.isSuccessful) throw IOException("汽水服务请求失败（HTTP ${response.code}）")
                val label = if (signer) "签名服务" else "汽水服务"
                val source = response.body?.source() ?: throw IOException("${label}响应为空")
                if (source.request(4L * 1024 * 1024 + 1)) throw IOException("${label}响应过大")
                val raw = source.readUtf8()
                check()
                if (raw.isBlank()) throw if (signer) SignerServiceFailure("签名服务响应为空")
                    else IOException("汽水服务响应为空，请检查签名服务")
                try {
                    JSONObject(raw)
                } catch (_: org.json.JSONException) {
                    throw IOException("${label}响应格式无效")
                }
            }
        } catch (error: IOException) {
            check()
            if (signer && error !is SignerServiceFailure && error !is TemporarySignerFailure) {
                throw SignerServiceFailure("无法访问汽水签名服务")
            }
            throw error
        } finally {
            access.end(call)
        }
    }

    private class TemporarySignerFailure : IOException("汽水签名服务暂时不可用")

    private companion object {
        val Json = "application/json; charset=utf-8".toMediaType()
    }
}

internal object QishuiSigner {
    val client = QishuiSignedClient(ThirdPartyServices, { Qishui.credentials })
}

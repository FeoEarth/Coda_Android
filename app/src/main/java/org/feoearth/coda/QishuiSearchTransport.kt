// SPDX-License-Identifier: AGPL-3.0-or-later
// Anonymous PC search protocol from Coda v0.1.5 QishuiPlayback.swift.
package org.feoearth.coda

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object QishuiSearchTransport {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(10, TimeUnit.SECONDS).build()
    private const val signer = "http://103.236.75.83:8899/sign"
    // SodaM's published service token. No user credentials are sent to the signer.
    private const val signerToken = "b356ad402bc31ee9e5a99cfdbf41eaa39961a562251c3359"

    fun fetch(entity: String, query: String, cursor: String): JSONObject {
        val time = System.currentTimeMillis()
        val params = sortedMapOf(
            "aid" to "386088", "app_name" to "luna_pc", "region" to "cn", "geo_region" to "cn", "os_region" to "cn",
            "sim_region" to "", "device_id" to "$time", "cdid" to "", "iid" to "${time + 1}",
            "version_name" to "3.3.0", "version_code" to "30030000", "channel" to "official", "build_mode" to "master",
            "network_carrier" to "", "ac" to "wifi", "tz_name" to "Asia/Shanghai", "resolution" to "",
            "device_platform" to "windows", "device_type" to "Windows", "os_version" to "Windows 11", "fp" to "$time",
            "q" to query, "cursor" to cursor, "count" to "20",
        )
        val url = "https://api.qishui.com/luna/pc/search/$entity".toHttpUrl().newBuilder()
        for ((name, value) in params) url.addQueryParameter(name, value)
        val headers = mapOf("User-Agent" to "LunaPC/3.3.0(359450208)", "x-luna-background-type" to "foreground",
            "x-luna-is-background-req" to "0", "x-luna-is-local-user" to "1")
        val payload = JSONObject().put("url", url.build().toString()).put("method", "GET")
            .put("body", "").put("headers", JSONObject(headers)).put("ts_ms", time)
        val response = execute(Request.Builder().url(signer).header("Authorization", "Bearer $signerToken")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build())
        if (!response.optBoolean("ok", true)) throw IOException("汽水音乐搜索签名失败")
        for ((field, name) in listOf("ms_token" to "msToken", "a_bogus" to "a_bogus")) {
            response.string(field)?.let { url.addQueryParameter(name, it) }
        }
        val request = Request.Builder().url(url.build())
        for ((name, value) in headers) request.header(name, value)
        val signatureHeaders = response.optJSONObject("headers")
        for (name in listOf("x-helios", "x-medusa")) {
            val value = listOfNotNull(signatureHeaders, response).firstNotNullOfOrNull { fields ->
                fields.keys().asSequence().firstOrNull { it.equals(name, true) }?.let { fields.string(it) }
            }?.takeIf { it.none { char -> char.code !in 32..126 } } ?: throw IOException("汽水音乐搜索签名不完整")
            request.header(name, value)
        }
        return execute(request.build())
    }

    private fun execute(request: Request): JSONObject = client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("汽水音乐搜索失败（HTTP ${response.code}）")
        val body = response.body?.string()?.takeIf(String::isNotBlank) ?: throw IOException("汽水音乐搜索响应为空")
        JSONObject(body)
    }
}

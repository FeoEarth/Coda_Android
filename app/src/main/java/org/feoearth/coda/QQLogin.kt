// SPDX-License-Identifier: AGPL-3.0-or-later
// Native adaptation of the upstream Coda QQMusicAuth.swift QR and OAuth flow.
package org.feoearth.coda

import org.json.JSONObject
import java.io.IOException
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

internal class QQLogin {
    private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
    private var qrSignature: String? = null

    fun qrImage(): ByteArray {
        val options = mapOf("appid" to "716027609", "e" to "2", "l" to "M", "s" to "3", "d" to "72",
            "v" to "4", "t" to String.format(Locale.ROOT, "%.6f", Math.random()), "daid" to "383",
            "pt_3rd_aid" to "100497308")
        val response = send(url("https://ssl.ptlogin2.qq.com/ptqrshow", options))
        val token = cookies.cookieStore.cookies.firstOrNull { it.name == "qrsig" }?.value?.takeIf(::validValue)
        if (response.status != 200 || token == null || response.bytes.size !in 16..1_000_000) {
            throw IOException("获取 QQ 二维码失败")
        }
        qrSignature = token
        return response.bytes
    }

    fun poll(): LoginPoll {
        val token = qrSignature ?: return LoginPoll(800, emptyMap())
        val parameters = mapOf(
            "u1" to "https://graph.qq.com/oauth2.0/login_jump", "ptqrtoken" to hash33(token).toString(),
            "ptredirect" to "0", "h" to "1", "t" to "1", "g" to "1", "from_ui" to "1", "ptlang" to "2052",
            "action" to "0-0-${System.currentTimeMillis()}", "js_ver" to "22080914", "js_type" to "1", "login_sig" to "",
            "pt_uistyle" to "40", "aid" to "716027609", "daid" to "383", "pt_3rd_aid" to "100497308",
            "o1vId" to "49283d5cbb01a744d46314da4608d929",
        )
        val result = send(url("https://ssl.ptlogin2.qq.com/ptqrlogin", parameters), qrCookie = token)
        val fields = parseCallback(result.bytes.toString(Charsets.UTF_8))
        val status = fields.firstOrNull() ?: throw IOException("无法识别 QQ 扫码状态")
        return when (status) {
            "0" -> LoginPoll(803, oauth(fields.getOrNull(2), fields.getOrNull(5)))
            "65", "68" -> LoginPoll(800, emptyMap())
            "67" -> LoginPoll(802, emptyMap())
            "66" -> LoginPoll(801, emptyMap())
            else -> throw IOException("QQ 登录未完成（$status）")
        }
    }

    private fun oauth(redirect: String?, nickname: String?): Map<String, String> {
        var target = runCatching { URI(redirect.orEmpty()) }.getOrNull()?.takeIf(::qqURL)
            ?: throw IOException("无效的 QQ 授权跳转")
        for (hop in 0 until 6) {
            val response = send(target, qrCookie = qrSignature.takeIf { target.path == "/check_sig" })
            if (response.status >= 400) throw IOException("QQ 授权会话建立失败")
            val next = response.location?.let { runCatching { target.resolve(it) }.getOrNull() }
            if (response.status !in 300..399 || next == null) break
            if (!qqURL(next)) throw IOException("无效的 QQ 授权跳转")
            target = next
        }
        val authorize = URI("https://graph.qq.com/oauth2.0/authorize")
        val graphCookies = cookieHeader(authorize)
        val values = graphCookies.split(';').mapNotNull {
            val pair = it.trim().split('=', limit = 2)
            if (pair.size != 2) null else pair[0] to pair[1]
        }.toMap()
        val graphKey = values["p_skey"] ?: values["skey"] ?: throw IOException("QQ 未建立授权会话")
        val fields = mapOf(
            "response_type" to "code", "client_id" to "100497308",
            "redirect_uri" to "https://y.qq.com/portal/wx_redirect.html?login_type=1&surl=https://y.qq.com/",
            "scope" to "all", "state" to "state", "switch" to "", "from_ptlogin" to "1", "src" to "1",
            "update_auth" to "1", "openapi" to "80901010_1030", "g_tk" to hash5381(graphKey).toString(),
            "auth_time" to System.currentTimeMillis().toString(), "ui" to "DFEC5395-9E69-4D3E-96A6-300BB770874D",
        )
        val auth = send(authorize, form(fields), "application/x-www-form-urlencoded", referer = "https://graph.qq.com/")
        val callback = auth.location?.let { runCatching { authorize.resolve(it) }.getOrNull() }
        val code = callback?.takeIf { auth.status in 300..399 && it.host == "y.qq.com" && qqURL(it) }
            ?.rawQuery?.split('&')?.firstOrNull { it.startsWith("code=") }
            ?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") }?.takeIf(::validValue)
            ?: throw IOException("QQ 授权未返回凭证")
        val login = JSONObject().put("comm", JSONObject().put("g_tk", 5381).put("platform", "yqq").put("ct", 24).put("cv", 0))
            .put("req", JSONObject().put("module", "QQConnectLogin.LoginServer").put("method", "QQLogin")
                .put("param", JSONObject().put("code", code)))
        val response = send(URI("https://u.y.qq.com/cgi-bin/musicu.fcg"), login.toString(), "application/json",
            referer = "https://y.qq.com/")
        if (response.status !in 200..299) throw IOException("QQ 音乐登录失败")
        val envelope = JSONObject(response.bytes.toString(Charsets.UTF_8))
        val rpc = envelope.optJSONObject("req")
        val data = rpc?.optJSONObject("data")
        if (envelope.optInt("code", -1) != 0 || rpc.optCode() != 0 || data == null) throw IOException("QQ 音乐拒绝登录")
        val id = listOf(data.optString("str_musicid"), data.optString("musicid")).firstOrNull {
            it.matches(Regex("[1-9][0-9]{0,19}"))
        } ?: throw IOException("QQ 账号无效")
        val key = data.optString("musickey").takeIf(::validValue) ?: throw IOException("QQ 音乐凭证无效")
        val account = mutableMapOf("uin" to id, "qqmusic_key" to key, "nickname" to nickname.orEmpty().take(100))
        for (field in listOf("encryptUin", "openid", "unionid", "refresh_token", "refresh_key", "musickeyCreateTime", "keyExpiresIn")) {
            data.optString(field).takeIf(::validValue)?.let { account[field] = it }
        }
        return account
    }

    private fun JSONObject?.optCode(): Int = this?.optInt("code", -1) ?: -1

    private fun send(
        uri: URI, body: String? = null, type: String? = null,
        referer: String = "https://xui.ptlogin2.qq.com/", qrCookie: String? = null,
    ): Reply {
        if (!qqURL(uri)) throw IOException("无效的 QQ 登录地址")
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", ua)
            connection.setRequestProperty("Referer", referer)
            val stored = cookieHeader(uri).split(';').map(String::trim)
                .filterNot { it.isBlank() || qrCookie != null && it.startsWith("qrsig=") }
            val header = (stored + listOfNotNull(qrCookie?.let { "qrsig=$it" })).joinToString("; ")
            if (header.isNotBlank()) connection.setRequestProperty("Cookie", header)
            if (body != null) {
                connection.doOutput = true
                connection.requestMethod = "POST"
                connection.setRequestProperty("Content-Type", type)
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            val received = connection.headerFields.filterKeys { it != null }
                .mapValues { (name, values) ->
                    if (name.equals("Set-Cookie", true) || name.equals("Set-Cookie2", true)) {
                        values.map { cookie ->
                            domainAttribute.replace(cookie) { match ->
                                val domain = match.groupValues[2]
                                val host = uri.host.lowercase(Locale.ROOT)
                                val normalized = domain.lowercase(Locale.ROOT)
                                if (!normalized.startsWith(".") && host.endsWith(".$normalized")) {
                                    match.groupValues[1] + "." + domain
                                } else match.value
                            }
                        }
                    } else values
                }
            cookies.put(uri, received)
            val bytes = if (status in 200..299) connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (output.size() + size > 1_000_000) throw IOException("QQ 登录响应过大")
                    output.write(buffer, 0, size)
                }
                output.toByteArray()
            } else ByteArray(0)
            return Reply(status, bytes, connection.getHeaderField("Location"))
        } finally {
            connection.disconnect()
        }
    }

    private fun cookieHeader(uri: URI): String =
        cookies.get(uri, emptyMap()).entries.filter { it.key.equals("Cookie", true) }.flatMap { it.value }.joinToString("; ")

    private data class Reply(val status: Int, val bytes: ByteArray, val location: String?)

    companion object {
        private val domainAttribute = Regex("""(;\s*domain=)([A-Za-z0-9.-]+)""", RegexOption.IGNORE_CASE)
        private const val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"

        internal fun qqURL(uri: URI): Boolean {
            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            return uri.scheme == "https" && uri.userInfo == null && uri.port in listOf(-1, 443) &&
                (host == "qq.com" || host.endsWith(".qq.com"))
        }

        internal fun parseCallback(response: String): List<String> {
            if (!response.trimStart().startsWith("ptuiCB(")) return emptyList()
            return Regex("""'((?:\\.|[^'\\])*)'""").findAll(response).take(8).map { field ->
                field.groupValues[1].replace("\\'", "'").replace("\\/", "/")
            }.toList()
        }

        private fun hash33(text: String): Int = text.fold(0) { hash, letter -> hash * 33 + letter.code } and Int.MAX_VALUE
        internal fun hash5381(text: String): Int = text.fold(5381) { hash, letter -> hash * 33 + letter.code } and Int.MAX_VALUE

        private fun validValue(value: String): Boolean = value.length in 1..4096 && value.all { it.code in 33..126 && it !in ";," }
        private fun form(values: Map<String, String>): String = values.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        private fun url(base: String, parameters: Map<String, String>) = URI("$base?${form(parameters)}")
    }
}

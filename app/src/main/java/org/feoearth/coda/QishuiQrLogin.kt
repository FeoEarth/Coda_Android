// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val PassportOrigin = "https://api.qishui.com"
private val passportDomains = setOf("qishui.com", "zijieapi.com", "yhgfb-cn-static.com", "bytetos.com", "bytegoofy.com", "bytegecko.com")
private val bridgeHosts = setOf("auth.zijieapi.com", "bff-pc.qishui.com")

internal fun qishuiScanUrl(index: String): String {
    val url = index.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.host == "bff-pc.qishui.com" && it.username.isEmpty() && it.password.isEmpty() && it.port == 443
    } ?: throw IOException("汽水音乐扫码地址无效")
    val token = url.queryParameter("token")?.takeIf(String::isNotBlank) ?: throw IOException("汽水音乐扫码标识缺失")
    return "https://bff-pc.qishui.com/light/invoke/scan_login".toHttpUrl().newBuilder()
        .addQueryParameter("token", token).addQueryParameter("os", "Windows")
        .addQueryParameter("computer_name", "Coda Dev").build().toString()
}

internal object QishuiQrLogin {
    private val lock = Mutex()

    suspend fun login(context: Context, foreground: AccountLoginForeground, show: (String) -> Unit,
        status: (QrLoginPhase, String) -> Unit, verification: (WebView?) -> Unit): Map<String, String> = lock.withLock {
        val session = PassportWebSession(context)
        try {
            foreground.awaitActive()
            session.prepare()
            val result = session.send("/passport/web/get_qrcode/", query = mapOf(
                "next" to PassportOrigin, "need_logo" to "false", "need_short_url" to "false",
            ))
            val qr = result.optJSONObject("data") ?: result
            val token = qr.string("token") ?: throw IOException("汽水音乐二维码响应无效")
            val expiry = qr.optLong("expire_time")
            fun now() = SystemClock.elapsedRealtime()
            var deadline = now() + (if (expiry > 1_000_000_000L) expiry - System.currentTimeMillis() / 1000
                else if (expiry > 0) expiry.coerceAtMost(600) else 180).coerceAtLeast(0L) * 1000
            show(qishuiScanUrl(qr.optString("qrcode_index_url")))
            var scanned = false
            var failures = 0
            var processing = 0
            var confirmedSession: String? = null
            val form = mapOf("token" to token, "need_logo" to "false", "need_short_url" to "false",
                "is_frontier" to "true", "is_new_login" to "1", "next" to PassportOrigin)
            while (confirmedSession == null) {
                foreground.pause(3_000)
                if (now() >= deadline) throw LoginQrExpired()
                val response = try {
                    session.send("/passport/web/check_qrconnect/", form).also { failures = 0 }
                } catch (error: PassportNetworkFailure) {
                    if (++failures >= 8) throw error
                    continue
                }
                var answer = response.optJSONObject("data") ?: response
                var resultCode = answer.optInt("error_code", response.optInt("error_code", response.optInt("status_code")))
                if (resultCode == 2046) {
                    deadline = now() + 600_000
                    val decision = JSONObject(response.toString()).apply {
                        remove("data")
                        answer.keys().forEach { put(it, answer.get(it)) }
                    }
                    decision.put("verify_portrait_id", decision.string("verify_portrait_id") ?: session.portrait)
                    if (decision.optString("verify_from") == "verify_center") {
                        val expanded = session.send("/passport/safe/pack_verify_ways_data/",
                            (verificationFields(decision) - "is_login") + session.identity)
                        val fields = expanded.optJSONObject("data") ?: expanded
                        fields.keys().forEach { decision.put(it, fields.get(it)) }
                    }
                    verification(session.web)
                    try {
                        session.verify(decision)
                    } finally {
                        verification(null)
                    }
                    val retry = session.send("/passport/web/check_qrconnect/",
                        verificationFields(decision.opt("biz_params")) + form, mapOf("isResend" to "true"))
                    answer = retry.optJSONObject("data") ?: retry
                    resultCode = answer.optInt("error_code", retry.optInt("error_code", retry.optInt("status_code")))
                }
                val state = (answer.string("status", "qr_status") ?: response.string("status")).orEmpty().lowercase()
                if (state in setOf("expired", "cancelled", "canceled", "timeout", "-1") || resultCode in setOf(2, 10001))
                    throw LoginQrExpired()
                val confirmed = state in setOf("confirmed", "3", "success", "confirm")
                scanned = scanned || confirmed || state in setOf("1", "scanned", "scaned")
                if (resultCode != 0) {
                    if ((resultCode == 7 || (resultCode == 1049 && scanned)) && ++processing <= 3) {
                        status(QrLoginPhase.Confirming, "正在等待汽水音乐完成登录…")
                        foreground.pause(2_000)
                        continue
                    }
                    throw IOException("汽水音乐登录未完成（$resultCode）")
                }
                processing = 0
                when {
                    confirmed -> {
                        val cookies = session.cookies() + parsePassportCookies(answer.optString("session_cookie"))
                        confirmedSession = (cookies["sessionid"] ?: cookies["sessionid_ss"])?.takeIf(Qishui::validToken)
                        status(QrLoginPhase.Confirming, "正在验证汽水账号")
                    }
                    scanned -> status(QrLoginPhase.Confirming, "已扫码，请在汽水音乐中确认")
                    state in setOf("new", "unscanned") -> status(QrLoginPhase.Waiting, "等待使用汽水音乐扫码")
                    else -> throw IOException("汽水音乐返回了无法识别的扫码状态")
                }
            }
            val authenticated = checkNotNull(confirmedSession)
            foreground.finish { withContext(Dispatchers.IO) { Qishui.profile(mapOf("sessionid" to authenticated)) } }
        } finally {
            verification(null)
            session.close()
        }
    }
}

private class PassportNetworkFailure : IOException("汽水音乐登录网络异常，请重试")

@SuppressLint("SetJavaScriptEnabled")
private class PassportWebSession(private val context: Context) {
    private val manager = CookieManager.getInstance()
    private val cookieOrigins = listOf(PassportOrigin) + bridgeHosts.sorted().map { "https://$it" }
    private val initialCookies = cookieOrigins.associateWith { origin -> parsePassportCookies(manager.getCookie(origin).orEmpty()) }
    private val secureRandom = SecureRandom()
    private val preferences = context.getSharedPreferences("qishui-passport-device", Context.MODE_PRIVATE)
    val portrait = identifier("portrait") { UUID.randomUUID().toString().lowercase() + ".login" }
    private val device = identifier("device") { digits(16) }
    private val install = identifier("install") { digits(15) }
    val identity = mapOf("aid" to "386088", "device_id" to device, "did" to device, "install_id" to install, "iid" to install,
        "device_platform" to "PC", "version_code" to "3.5.2")
    val web = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
    }

    suspend fun prepare() {
        for ((origin, jar) in initialCookies) {
            for (name in jar.keys) {
                for (instruction in expiryCookies(origin, name)) {
                    suspendCancellableCoroutine { done ->
                        manager.setCookie(origin, instruction) { if (done.isActive) done.resume(Unit) }
                    }
                }
            }
        }
        withTimeout(20_000) {
            suspendCancellableCoroutine { ready ->
                web.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.isForMainFrame && request.url.toString().toHttpUrlOrNull()?.let { official(it) && it.host == "api.qishui.com" } != true

                    override fun onPageFinished(view: WebView, url: String) {
                        if (url == "$PassportOrigin/" && ready.isActive) ready.resume(Unit)
                    }
                }
                web.loadUrl("$PassportOrigin/")
            }
        }
        val seed = Base64.getUrlEncoder().encodeToString(ByteArray(88).also(secureRandom::nextBytes))
        execute("bootstrap", "const securitySeed=${JSONObject.quote(seed)};", 25_000)
    }

    suspend fun send(path: String, form: Map<String, String>? = null, query: Map<String, String> = emptyMap()): JSONObject {
        val endpoint = (PassportOrigin + path).toHttpUrl().newBuilder()
        val trace = UUID.randomUUID().toString().replace("-", "")
        val parameters = identity + mapOf("passport_jssdk_version" to "2.4.13", "passport_jssdk_type" to "normal",
            "is_from_ttaccountsdk" to "1", "language" to "zh", "account_sdk_source" to "web", "p_js_v" to "2.4.13",
            "p_js_t" to "pro", "p_zt" to "3.3.5", "p_ver" to "1.0.29", "p_bd" to "1.0.0.41",
            "is_from_iesaccountsaas" to "1", "request_host" to "app%3A%2F%2Fresources", "is_new_login" to "1",
            "biz_trace_id" to trace.take(8)) + query
        parameters.toSortedMap().forEach { (name, value) -> endpoint.addQueryParameter(name, value) }
        val encoded = form?.let { fields ->
            val body = FormBody.Builder().apply { fields.toSortedMap().forEach { (key, value) -> add(key, value) } }.build()
            okio.Buffer().also(body::writeTo).readUtf8()
        }
        val headers = JSONObject().put("Accept", "application/json, text/javascript")
            .put("X-Tt-Passport-Verify-Portrait", portrait).put("X-Tt-Passport-Trace-Id", trace.take(8))
            .put("X-Tt-Trace-Id", "00-$trace-${trace.take(16)}-01")
        val cookies = cookies()
        (cookies["passport_csrf_token"] ?: cookies["passport_csrf_token_default"])?.let {
            headers.put("X-Tt-Passport-Csrf-Token", it)
        }
        if (encoded != null) {
            headers.put("Content-Type", "application/x-www-form-urlencoded")
            val digest = java.security.MessageDigest.getInstance("MD5").digest(encoded.toByteArray())
            headers.put("X-Ss-Stub", digest.joinToString("") { "%02X".format(it) })
        }
        val args = "const address=${JSONObject.quote(endpoint.build().toString())};" +
            "const method=${JSONObject.quote(if (form == null) "GET" else "POST")};" +
            "const headers=$headers;const body=${encoded?.let(JSONObject::quote) ?: "null"};"
        val value = execute("sendScript", args, 23_000) as? JSONObject ?: throw PassportNetworkFailure()
        if (value.optInt("status") !in 200..299) throw PassportNetworkFailure()
        if (value.optInt("signatureLength") != 44 || value.optInt("msTokenLength") != 120 ||
            value.optInt("browserInfoLength") <= 0 || !value.optBoolean("sessionTokenMatches")) {
            throw IOException("汽水音乐官方登录组件未完成请求签名")
        }
        return JSONObject(value.optString("text"))
    }

    suspend fun verify(decision: JSONObject) {
        val resource = decision.opt("url")
        val address = when (resource) {
            is JSONObject -> {
                val host = resource.optString("host").removePrefix("https://")
                if (host.any { it in "/@?#" }) throw IOException("汽水音乐验证地址无效")
                val path = resource.optString("path")
                "https://$host/${path.trimStart('/')}"
            }
            is String -> resource
            else -> ""
        }
        val url = PassportOrigin.toHttpUrl().resolve(address)?.takeIf { official(it) && address.isNotBlank() }
            ?: throw IOException("汽水音乐验证地址无效")
        decision.put("url", url.toString())
        for (asset in listOf("react.production.min", "react-dom.production.min")) evaluate(script(asset))
        val result = execute("verificationScript", "const decision=$decision;const general=${JSONObject(identity)};", 610_000,
            bridge = true) as? JSONObject
        if (result?.optBoolean("status") != true) throw IOException("汽水音乐安全验证未完成")
    }

    fun cookies(): Map<String, String> = parsePassportCookies(manager.getCookie(PassportOrigin).orEmpty())

    fun close() {
        web.evaluateJavascript("window.codaCancelVerification?.();window.codaActivePassportRequest?.abort()", null)
        web.stopLoading()
        for ((origin, original) in initialCookies) {
            val current = parsePassportCookies(manager.getCookie(origin).orEmpty())
            for (name in current.keys) expiryCookies(origin, name).forEach { manager.setCookie(origin, it) }
            for ((name, value) in original) manager.setCookie(origin, "$name=$value; Path=/; Secure")
        }
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        web.destroy()
    }

    private suspend fun execute(name: String, args: String, timeout: Long, bridge: Boolean = false): Any? {
        return withTimeout(timeout) {
            evaluate("window.codaAndroidResult=null;(async()=>{$args\n${script(name)}\n})()" +
                ".then(value=>{window.codaAndroidResult=JSON.stringify({value})}," +
                "()=>{window.codaAndroidResult=JSON.stringify({failed:true})});void 0")
            while (true) {
                if (bridge) drainBridge()
                val value = evaluate("window.codaAndroidResult") as? String
                if (value != null) {
                    val result = JSONObject(value)
                    if (result.optBoolean("failed")) {
                        if (name == "sendScript") throw PassportNetworkFailure()
                        throw IOException("汽水音乐官方登录组件执行失败")
                    }
                    return@withTimeout result.opt("value")
                }
                delay(if (bridge) 110 else 65)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
    }

    private suspend fun drainBridge() {
        val request = (evaluate("JSON.stringify(window.codaAndroidBridge.shift() ?? null)") as? String)
            ?.let { JSONTokener(it).nextValue() } as? JSONObject ?: return
        val id = request.optString("id").toIntOrNull() ?: return
        val url = request.optString("url").toHttpUrlOrNull()?.takeIf { official(it) && it.host in bridgeHosts }
        val method = request.optString("method")
        val result = if (url == null || method !in setOf("GET", "POST", "OPTIONS")) null else withContext(Dispatchers.IO) {
            try {
                val contentType = request.optJSONObject("headers")?.string("Content-Type", "content-type")
                val body = if (method == "POST") request.optString("body").take(256_000).toRequestBody(contentType?.toMediaTypeOrNull()) else null
                val builder = Request.Builder().url(url).method(method, body)
                cookiesFor(url)?.let { builder.header("Cookie", it) }
                for (header in listOf("Accept", "X-Tt-Passport-Csrf-Token", "X-Tt-Trace-Id", "X-Tt-Passport-Verify-Portrait")) {
                    request.optJSONObject("headers")?.string(header, header.lowercase())?.let { builder.header(header, it) }
                }
                client.newCall(builder.build()).execute().use { response ->
                    response.headers.values("Set-Cookie").forEach { manager.setCookie(url.toString(), it) }
                    val input = response.body?.byteStream()
                    val bytes = input?.readNBytesBounded(512_000) ?: ByteArray(0)
                    JSONObject().put("status", response.code).put("body", bytes.toString(Charsets.UTF_8))
                        .put("url", url.toString()).put("headers", response.headers.toString().lineSequence()
                            .filterNot { it.startsWith("set-cookie:", ignoreCase = true) }.joinToString("\r\n"))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        evaluate("window.codaAndroidReplies[$id]?.(${result ?: "null"});void 0")
    }

    private fun expiryCookies(origin: String, name: String): List<String> {
        val suffix = origin.toHttpUrl().host.substringAfter('.')
        val expiry = "$name=; Max-Age=0; Path=/; Secure"
        return listOf(expiry, "$expiry; Domain=$suffix")
    }

    private fun cookiesFor(url: HttpUrl) = manager.getCookie(url.toString())
    private fun script(name: String) = context.assets.open("qishui_login/$name.js").bufferedReader().use { it.readText() }
    private suspend fun evaluate(code: String): Any? = suspendCancellableCoroutine { continuation ->
        if (web.url != "$PassportOrigin/") {
            continuation.resumeWithException(IOException("汽水音乐登录页面来源已变更"))
        } else web.evaluateJavascript(code) { value ->
            if (continuation.isActive) continuation.resume(value?.let { runCatching { JSONTokener(it).nextValue() }.getOrNull() })
        }
    }

    private fun identifier(key: String, create: () -> String) = preferences.getString(key, null)
        ?: create().also { preferences.edit().putString(key, it).apply() }
    private fun digits(count: Int) = buildString { append(1 + secureRandom.nextInt(9)); repeat(count - 1) { append(secureRandom.nextInt(10)) } }

    private companion object {
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS).build()
    }
}

private fun parsePassportCookies(header: String): Map<String, String> = header.split(';').mapNotNull { entry ->
    val name = entry.substringBefore('=').trim()
    val value = entry.substringAfter('=', "").trim()
    if (name.matches(Regex("[A-Za-z0-9_-]{1,120}")) && value.isNotBlank()) name to value else null
}.toMap()

private fun verificationFields(raw: Any?): Map<String, String> {
    val objectValue = when (raw) {
        is JSONObject -> raw
        is String -> runCatching { JSONObject(raw) }.getOrNull()
        else -> null
    } ?: return emptyMap()
    return objectValue.keys().asSequence().filter { it.matches(Regex("[A-Za-z0-9_-]{1,120}")) }
        .mapNotNull { key -> objectValue.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.let { key to it } }.toMap()
}

private fun official(url: HttpUrl): Boolean = url.isHttps && url.port == 443 &&
    url.username.isEmpty() && url.password.isEmpty() &&
    passportDomains.any { url.host == it || url.host.endsWith(".$it") }

private fun java.io.InputStream.readNBytesBounded(max: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (output.size() < max) {
        val count = read(buffer, 0, minOf(buffer.size, max - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

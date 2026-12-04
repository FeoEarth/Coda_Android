// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import android.content.Context
import android.net.Uri
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context as JsContext
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class LxSource(private val context: Context) {
    private val file = android.util.AtomicFile(java.io.File(context.filesDir, "lx-source.js"))
    private val preferences = context.getSharedPreferences("coda", Context.MODE_PRIVATE)

    fun available() = file.baseFile.isFile
    fun enabled() = available() && preferences.getBoolean("lx-enabled", false)

    fun setEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("lx-enabled", enabled).apply()
    }

    fun remove() {
        setEnabled(false)
        file.delete()
    }

    fun importFile(uri: Uri) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取音源文件")
        install(input.use { readLimit(it, MAX_SCRIPT) })
    }

    fun importUrl(address: String) {
        val uri = publicUrl(address.trim())
        val response = client.newCall(Request.Builder().url(uri.toASCIIString()).build()).execute()
        response.use {
            if (!it.isSuccessful) throw IOException("音源下载失败（HTTP ${it.code}）")
            val stream = it.body?.byteStream() ?: throw IOException("音源为空")
            install(readLimit(stream, MAX_SCRIPT))
        }
    }

    private fun install(bytes: ByteArray) {
        val script = bytes.toString(Charsets.UTF_8)
        if (script.isBlank() || !script.contains("lx.") || script.contains('\uFFFD')) throw IOException("无法识别 LX 音源文件")
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
            setEnabled(false)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    fun audioResource(track: Track, quality: AudioQuality, exact: Boolean = false): OfficialAudio? {
        val url = runtime(track)?.resolve(quality, exact) ?: return null
        val audio = OfficialAudioProbe.remote(url, referer = null, track.duration, imported = true)
        return audio
    }

    private fun runtime(track: Track): LxRuntime? {
        if (!enabled()) return null
        val info = JSONObject().put("name", track.title).put("singer", track.artist).put("albumName", track.album)
            .put("interval", String.format(Locale.ROOT, "%02d:%02d", track.duration / 60_000, track.duration / 1000 % 60))
            .put("img", track.artwork.orEmpty()).put("albumId", "").put("types", org.json.JSONArray())
            .put("_types", JSONObject()).put("typeUrl", JSONObject())
        val parts = track.id.split(':', limit = 2)
        val source = when {
            parts.size == 1 && track.id.toLongOrNull() != null -> "wy"
            parts[0] == "qq" -> "tx"
            parts[0] == "kugou" -> "kg"
            parts[0] == "bodian" -> "kw"
            else -> return null
        }
        val id = parts.last()
        info.put("source", source).put("songmid", id)
        when (source) {
            "tx" -> info.put("strMediaMid", track.mediaMid ?: id)
            "kg" -> info.put("hash", id.uppercase(Locale.ROOT)).put("albumAudioId", track.mediaMid.orEmpty())
                .put("songmid", track.mediaMid ?: id.uppercase(Locale.ROOT))
        }
        val prelude = context.assets.open("lx-host.js").bufferedReader().use { it.readText() }
        val script = file.readFully().toString(Charsets.UTF_8)
        return LxRuntime(prelude, script, source, info)
    }

    companion object {
        private const val MAX_SCRIPT = 1_048_576
        val mediaHttpClient: OkHttpClient = client.newBuilder().callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS).build()
    }
}

internal class LxRuntime(
    private val prelude: String, private val script: String, private val source: String, private val info: JSONObject,
) {
    private val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
    private val secret = UUID.randomUUID().toString()
    private val timers = PriorityQueue<Timer>(compareBy(Timer::at))
    private val requests = ArrayDeque<JSONObject>()
    private val cancelled = mutableSetOf<String>()
    private var initialized: JSONObject? = null
    private var reply: JSONObject? = null
    private var totalOperations = 0
    private val job = UUID.randomUUID().toString()

    private class Timeout : RuntimeException("音源脚本执行超时")
    private data class Timer(val id: Int, val at: Long)
    private val factory = object : ContextFactory() {
        override fun makeContext(): JsContext = super.makeContext().apply {
            isInterpretedMode = true
            languageVersion = JsContext.VERSION_ECMASCRIPT
            instructionObserverThreshold = 5000
            setClassShutter { false }
            maximumInterpreterStackDepth = 128
        }

        override fun observeInstructionCount(cx: JsContext, instructionCount: Int) = checkTime()
    }

    fun resolve(requested: AudioQuality = AudioQuality.Standard, exact: Boolean = false): URI? = factory.call { cx ->
        val scope = cx.initSafeStandardObjects(null, false)
        val host = cx.newObject(scope)
        fun bridge(name: String, implementation: (Array<out Any>) -> Any?) {
            val call = object : BaseFunction() {
                override fun call(cx: JsContext, scope: Scriptable, thisObj: Scriptable, args: Array<out Any>): Any? =
                    implementation(args)
            }
            call.parentScope = scope
            ScriptableObject.putProperty(host, name, call)
        }
        fun text(args: Array<out Any>, i: Int) = args.getOrNull(i)?.let(JsContext::toString).orEmpty().take(1_048_576)
        bridge("call") { args ->
            if (text(args, 0) == secret) {
                val data = JSONObject(text(args, 2))
                when (text(args, 1)) {
                    "inited" -> initialized = data.optJSONObject("sources") ?: JSONObject()
                    "reply" -> if (data.optString("id") == job) reply = data
                    "request" -> if (++totalOperations <= 24) requests.addLast(data) else throw Timeout()
                    "cancel" -> if (cancelled.size < 24) cancelled.add(data.optString("id"))
                }
            }
            null
        }
        bridge("setTimeout") { args ->
            if (text(args, 0) == secret) {
                if (++totalOperations > 128) throw Timeout()
                val id = text(args, 1).toIntOrNull() ?: 0
                val delay = (text(args, 2).toDoubleOrNull() ?: 0.0).coerceIn(0.0, 12_000.0).toLong()
                timers.add(Timer(id, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delay)))
            }
            null
        }
        bridge("md5") { args ->
            MessageDigest.getInstance("MD5").digest(text(args, 0).toByteArray())
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
        }
        bridge("aesEncrypt") { args -> runCatching {
            val key = SecretKeySpec(Base64.getDecoder().decode(text(args, 1)), "AES")
            when (text(args, 3).lowercase(Locale.ROOT)) {
                "aes-128-cbc" -> Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                    init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(Base64.getDecoder().decode(text(args, 2))))
                }
                "aes-128-ecb" -> Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, key) }
                else -> return@runCatching null
            }.doFinal(Base64.getDecoder().decode(text(args, 0))).let(Base64.getEncoder()::encodeToString)
        }.getOrNull() }
        bridge("rsaEncrypt") { args -> runCatching {
            val publicKey = text(args, 1).replace("-----BEGIN PUBLIC KEY-----", "").replace("-----END PUBLIC KEY-----", "")
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(publicKey)))
            Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, key) }
                .doFinal(Base64.getDecoder().decode(text(args, 0))).let(Base64.getEncoder()::encodeToString)
        }.getOrNull() }
        ScriptableObject.putProperty(scope, "__coda_host__", host)
        cx.evaluateString(scope, prelude, "lx-host", 1, null)
        val setup = ScriptableObject.getProperty(scope, "__coda_setup__") as Function
        setup.call(cx, scope, scope, arrayOf(secret, cx.newObject(scope)))
        cx.evaluateString(scope, script, "lx-source", 1, null)
        val action = ScriptableObject.getProperty(scope, "__coda_native__") as Function
        fun dispatch(kind: String, payload: String) {
            action.call(cx, scope, scope, arrayOf(secret, kind, payload))
            cx.processMicrotasks()
        }
        fun pump(condition: () -> Boolean) {
            while (!condition()) {
                checkTime()
                cx.processMicrotasks()
                if (condition()) return
                val task = requests.removeFirstOrNull()
                if (task != null) {
                    val id = task.optString("id")
                    if (id !in cancelled) dispatch("response", http(task, id).toString())
                } else {
                    val timer = timers.peek() ?: return
                    val millis = TimeUnit.NANOSECONDS.toMillis(timer.at - System.nanoTime())
                    if (millis > 0) Thread.sleep(millis.coerceAtMost(50))
                    else {
                        timers.remove()
                        dispatch("timer", timer.id.toString())
                    }
                }
            }
        }
        pump { initialized != null }
        val capability = initialized?.optJSONObject(source) ?: return@call null
        val qualities = capability.optJSONArray("qualitys") ?: return@call null
        val declared = (0 until qualities.length()).map(qualities::optString)
        val tokens = listOf("128k", "320k", "flac", "flac24bit")
        val target = when (requested) {
            AudioQuality.Standard -> 0
            AudioQuality.Higher, AudioQuality.Extra -> 1
            AudioQuality.Lossless -> 2
            else -> 3
        }
        val quality = if (exact) tokens[target].takeIf { it in declared }
            else tokens.take(target + 1).lastOrNull { it in declared } ?: tokens.firstOrNull { it in declared }
        if (quality == null) return@call null
        val call = JSONObject().put("id", job).put("source", source).put("action", "musicUrl")
            .put("info", JSONObject().put("type", quality).put("musicInfo", info))
        dispatch("call", call.toString())
        pump { reply != null }
        val result = reply ?: return@call null
        if (!result.optBoolean("ok")) return@call null
        publicUrl(result.getString("url"))
    }

    private fun checkTime() {
        if (System.nanoTime() > deadline || Thread.currentThread().isInterrupted) throw Timeout()
    }

    private fun http(input: JSONObject, id: String): JSONObject {
        val response = JSONObject().put("id", id)
        try {
            val uri = publicUrl(input.getString("url"))
            val method = input.optString("method", "GET").uppercase(Locale.ROOT)
            if (method !in setOf("GET", "HEAD", "POST")) throw IOException("不支持的请求方法")
            val json = input.opt("body")?.takeUnless { it == JSONObject.NULL }
            val form = input.optJSONObject("form")
            if (!input.isNull("formData")) throw IOException("不支持 multipart 音源请求")
            val formData = form?.keys()?.asSequence()?.joinToString("&") {
                "${URLEncoder.encode(it, "UTF-8")}=${URLEncoder.encode(form.optString(it), "UTF-8")}"
            }
            val bodyType = if (formData == null) "application/json" else "application/x-www-form-urlencoded"
            val data = if (method == "POST") (formData ?: json?.toString().orEmpty()).toRequestBody(bodyType.toMediaType()) else null
            val headers = input.optJSONObject("headers")
            val request = Request.Builder().url(uri.toASCIIString()).method(method, data)
            headers?.keys()?.asSequence()?.take(32)?.forEach { name ->
                if (name.lowercase(Locale.ROOT) !in blockedHeaders) request.header(name, headers.optString(name).take(4096))
            }
            val network = client.newCall(request.build())
            network.timeout().timeout(TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceIn(1, 5_000), TimeUnit.MILLISECONDS)
            network.execute().use { reply ->
                val bytes = reply.body?.byteStream()?.let { readLimit(it, 2_000_000) } ?: ByteArray(0)
                response.put("response", JSONObject().put("statusCode", reply.code).put("statusMessage", reply.message)
                    .put("headers", JSONObject(reply.headers.toMultimap().mapValues { it.value.joinToString(", ") }))
                    .put(if (input.optBoolean("binary")) "bodyBase64" else "body",
                        if (input.optBoolean("binary")) Base64.getEncoder().encodeToString(bytes) else bytes.toString(Charsets.UTF_8)))
            }
        } catch (error: Exception) {
            response.put("error", "音源网络请求失败")
        }
        return response
    }
}

private val blockedHeaders = setOf("host", "connection", "content-length", "transfer-encoding", "proxy-authorization")
private val publicDns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> = Dns.SYSTEM.lookup(hostname).also { addresses ->
        if (addresses.isEmpty() || addresses.any(::localAddress)) throw UnknownHostException("音源地址必须指向公网")
    }
}
private val client = OkHttpClient.Builder().dns(publicDns).proxy(java.net.Proxy.NO_PROXY).followRedirects(false)
    .followSslRedirects(false).callTimeout(8, TimeUnit.SECONDS).build()

private fun localAddress(address: InetAddress): Boolean {
    val bytes = address.address.map { it.toInt() and 255 }
    return address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress ||
        (bytes.size == 4 && (bytes[0] == 0 || bytes[0] == 100 && bytes[1] in 64..127 || bytes[0] >= 224)) ||
        (bytes.size == 16 && (bytes[0] and 0xfe) == 0xfc)
}
private fun publicUrl(value: String): URI {
    val uri = runCatching { URI(value) }.getOrNull() ?: throw IOException("无效的音源地址")
    val host = uri.host ?: throw IOException("无效的音源地址")
    val topLevel = host.trimEnd('.').substringAfterLast('.', "")
    if (uri.scheme != "https" || uri.userInfo != null ||
        !topLevel.matches(Regex("(?:[A-Za-z]{2,63}|xn--[A-Za-z0-9-]{1,59})"))
    ) {
        throw IOException("音源只支持公网 HTTPS 地址")
    }
    return uri
}

private fun readLimit(input: java.io.InputStream, max: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return output.toByteArray()
        if (output.size() + count > max) throw IOException("音源数据超过大小限制")
        output.write(buffer, 0, count)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import android.content.Context
import android.net.Uri
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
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

internal data class CustomAudioSource(
    val id: String, val name: String, val importedFrom: String?, val enabled: Boolean,
    val origins: Set<String> = emptySet(),
)

internal class CustomSourceApprovalRequired(val origin: String) : IOException("请先授权音源访问 $origin")

internal class LxSource private constructor(private val context: Context) {
    private val legacy = android.util.AtomicFile(File(context.filesDir, "lx-source.js"))
    private val folder = File(context.filesDir, "audio-sources")
    private val prefs = context.getSharedPreferences("audio-sources", Context.MODE_PRIVATE)
    private val items = MutableStateFlow(read())
    val sources = items.asStateFlow()
    private val blocked = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingOrigins = blocked.asStateFlow()
    private val calls = mutableMapOf<String, MutableSet<okhttp3.Call>>()

    init {
        if (legacy.baseFile.isFile && prefs.getString("items", null) == null) {
            runCatching { install(legacy.readFully(), "LX 自定义音源", null) }
                .onSuccess { legacy.delete() }
        }
    }

    fun find(id: String): CustomAudioSource? = sources.value.firstOrNull { it.id == id }

    @Synchronized
    fun move(id: String, direction: Int) {
        val list = items.value.toMutableList()
        val from = list.indexOfFirst { it.id == id }
        val to = from + direction
        if (from in list.indices && to in list.indices) {
            val item = list.removeAt(from)
            list.add(to, item)
            save(list)
        }
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        save(items.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
        if (!enabled) cancel(id)
    }

    @Synchronized
    fun grant(id: String, address: String) {
        val origin = originOf(publicUrl(address.trim()))
        save(items.value.map { if (it.id == id) it.copy(origins = it.origins + origin) else it })
        if (blocked.value[id] == origin) blocked.value = blocked.value - id
    }

    @Synchronized
    fun revoke(id: String, origin: String) {
        save(items.value.map { if (it.id == id) it.copy(origins = it.origins - origin) else it })
        cancel(id)
    }

    @Synchronized
    fun remove(id: String) {
        if (find(id) == null) return
        save(items.value.filterNot { it.id == id })
        blocked.value = blocked.value - id
        cancel(id)
        scriptFile(id).delete()
    }

    fun importFile(uri: Uri) {
        val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取音源文件")
        install(input.use { readLimit(it, MAX_SCRIPT) }, name ?: "LX 音源", null)
    }

    fun importUrl(address: String) {
        val uri = publicUrl(address.trim())
        client.newCall(Request.Builder().url(uri.toASCIIString()).build()).execute().use {
            if (!it.isSuccessful) throw IOException("音源下载失败（HTTP ${it.code}）")
            val stream = it.body?.byteStream() ?: throw IOException("音源为空")
            install(readLimit(stream, MAX_SCRIPT), uri.path.substringAfterLast('/').ifBlank { uri.host }, uri.toASCIIString())
        }
    }

    @Synchronized
    private fun install(bytes: ByteArray, label: String, address: String?) {
        val script = bytes.toString(Charsets.UTF_8)
        if (script.isBlank() || !script.contains("lx.") || script.contains('�')) throw IOException("无法识别 LX 音源文件")
        if (items.value.size >= 16) throw IOException("最多保存 16 个自定义音源")
        val id = UUID.randomUUID().toString()
        val name = Regex("""(?m)^\s*\*?\s*@name\s+([^\r\n]+)""").find(script.take(4096))?.groupValues?.get(1)
            ?.trim()?.takeIf(String::isNotBlank) ?: label
        check(folder.isDirectory || folder.mkdirs())
        val file = scriptFile(id)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
            save(items.value + CustomAudioSource(id, name.take(80), address, enabled = false))
        } catch (error: Exception) {
            file.failWrite(output)
            file.delete()
            throw error
        }
    }

    private fun scriptFile(id: String) = android.util.AtomicFile(File(folder, "$id.js"))

    private fun read(): List<CustomAudioSource> {
        val data = prefs.getString("items", null) ?: return emptyList()
        return runCatching { org.json.JSONArray(data).objects().mapNotNull {
            val id = it.string("id")?.takeIf { value -> runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false) }
                ?: return@mapNotNull null
            if (!scriptFile(id).baseFile.isFile) return@mapNotNull null
            val hosts = it.optJSONArray("origins")?.let { array ->
                (0 until array.length()).mapNotNull { index -> signerEndpoint(array.optString(index))?.let { url ->
                    originOf(URI(url.toString()))
                } }.toSet()
            }.orEmpty()
            CustomAudioSource(id, it.optString("name"), it.string("address"), it.optBoolean("enabled"), hosts)
        } }.getOrDefault(emptyList())
    }

    private fun save(records: List<CustomAudioSource>) {
        val entries = org.json.JSONArray(records.map {
            JSONObject().put("id", it.id).put("name", it.name).put("address", it.importedFrom)
                .put("enabled", it.enabled).put("origins", org.json.JSONArray(it.origins.toList()))
        })
        check(prefs.edit().putString("items", entries.toString()).commit())
        items.value = records
    }

    @Synchronized
    fun checkAddress(id: String, uri: URI) {
        val source = find(id)?.takeIf(CustomAudioSource::enabled) ?: throw IOException("此自定义音源已停用")
        val origin = originOf(uri)
        if (origin !in source.origins) {
            blocked.value = blocked.value + (id to origin)
            throw CustomSourceApprovalRequired(origin)
        }
    }

    @Synchronized
    private fun begin(id: String, uri: URI, call: okhttp3.Call) {
        checkAddress(id, uri)
        calls.getOrPut(id, ::linkedSetOf).add(call)
    }

    @Synchronized
    private fun end(id: String, call: okhttp3.Call) { calls[id]?.remove(call) }

    private fun cancel(id: String) { calls.remove(id)?.forEach(okhttp3.Call::cancel) }

    fun audioResource(id: String, track: Track, quality: AudioQuality, exact: Boolean = false): OfficialAudio? {
        val started = System.nanoTime()
        val url = runtime(id, track)?.resolve(quality, exact) ?: return null
        checkAddress(id, url)
        val probeClient = mediaHttpClient.newBuilder().callTimeout(8, TimeUnit.SECONDS).addInterceptor { chain ->
            val call = chain.call()
            begin(id, chain.request().url.toUri(), call)
            chain.proceed(chain.request())
        }.eventListener(object : okhttp3.EventListener() {
            override fun callEnd(call: okhttp3.Call) = end(id, call)
            override fun callFailed(call: okhttp3.Call, ioe: IOException) = end(id, call)
        }).build()
        val audio = OfficialAudioProbe.remote(url, referer = null, track.duration, importedClient = probeClient)
        checkAddress(id, url)
        return audio?.copy(responseMs = (System.nanoTime() - started) / 1_000_000)
    }

    private fun runtime(sourceId: String, track: Track): LxRuntime? {
        if (find(sourceId)?.enabled != true || track.privateCloud) return null
        val info = JSONObject().put("name", track.title).put("singer", track.artist).put("albumName", track.album)
            .put("interval", String.format(Locale.ROOT, "%02d:%02d", track.duration / 60_000, track.duration / 1000 % 60))
            .put("img", track.artwork.orEmpty()).put("albumId", "").put("types", org.json.JSONArray())
            .put("_types", JSONObject()).put("typeUrl", JSONObject())
        val source = when (track.playbackProvider) {
            MusicProvider.Netease -> "wy"
            MusicProvider.QQ -> "tx"
            MusicProvider.Kugou -> "kg"
            MusicProvider.Bodian -> "kw"
            else -> return null
        }
        val id = track.id.substringAfter(':', track.id)
        info.put("source", source).put("songmid", id)
        when (source) {
            "tx" -> info.put("strMediaMid", track.mediaMid ?: id)
            "kg" -> info.put("hash", id.uppercase(Locale.ROOT)).put("albumAudioId", track.mediaMid.orEmpty())
                .put("songmid", track.mediaMid ?: id.uppercase(Locale.ROOT))
        }
        val prelude = context.assets.open("lx-host.js").bufferedReader().use { it.readText() }
        val script = scriptFile(sourceId).readFully().toString(Charsets.UTF_8)
        return LxRuntime(prelude, script, source, info, { uri, call -> begin(sourceId, uri, call) },
            { call -> end(sourceId, call) })
    }

    companion object {
        private const val MAX_SCRIPT = 1_048_576
        private var instance: LxSource? = null
        @Synchronized fun obtain(context: Context): LxSource =
            instance ?: LxSource(context.applicationContext).also { instance = it }
        val mediaHttpClient: OkHttpClient = client.newBuilder().callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS).build()
    }
}

private fun originOf(uri: URI): String = uri.toASCIIString().toHttpUrlOrNull()
    ?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()?.toString()?.removeSuffix("/")
    ?: throw IOException("HTTPS 地址无效")

internal class LxRuntime(
    private val prelude: String, private val script: String, private val source: String, private val info: JSONObject,
    private val beginCall: (URI, okhttp3.Call) -> Unit = { _, _ -> },
    private val endCall: (okhttp3.Call) -> Unit = {},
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
            beginCall(uri, network)
            try {
            network.execute().use { reply ->
                val bytes = reply.body?.byteStream()?.let { readLimit(it, 2_000_000) } ?: ByteArray(0)
                response.put("response", JSONObject().put("statusCode", reply.code).put("statusMessage", reply.message)
                    .put("headers", JSONObject(reply.headers.toMultimap().mapValues { it.value.joinToString(", ") }))
                    .put(if (input.optBoolean("binary")) "bodyBase64" else "body",
                        if (input.optBoolean("binary")) Base64.getEncoder().encodeToString(bytes) else bytes.toString(Charsets.UTF_8)))
            }
            } finally { endCall(network) }
        } catch (error: CustomSourceApprovalRequired) {
            throw error
        } catch (_: Exception) {
            response.put("error", "音源网络请求失败")
        }
        return response
    }
}

private val blockedHeaders = setOf("host", "connection", "content-length", "transfer-encoding", "proxy-authorization", "cookie")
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

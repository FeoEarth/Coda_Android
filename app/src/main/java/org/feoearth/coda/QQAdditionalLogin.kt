// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda v0.1.4's QQMusicAdditionalLogin.
package org.feoearth.coda

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.TimeUnit

internal enum class QQLoginChannel(val scanner: String) {
    QQ("QQ App"), WeChat("微信"), MusicApp("QQ 音乐 App"),
}

internal class LoginQrExpired : IOException("二维码已过期，请刷新")

internal object QQAdditionalLogin {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .readTimeout(16, TimeUnit.SECONDS).build()

    suspend fun wechat(show: (ByteArray) -> Unit, scanned: () -> Unit): Map<String, String> {
        val appId = "wx48db31d50e334801"
        val entry = "https://open.weixin.qq.com/connect/qrconnect"
        val url = entry.toHttpUrl().newBuilder().addQueryParameter("appid", appId)
            .addQueryParameter("redirect_uri", "https://y.qq.com/portal/wx_redirect.html?login_type=2&surl=https://y.qq.com/")
            .addQueryParameter("response_type", "code").addQueryParameter("scope", "snsapi_login")
            .addQueryParameter("state", "STATE")
            .addQueryParameter("href", "https://y.qq.com/mediastyle/music_v17/src/css/popup_wechat.css#wechat_redirect").build()
        val html = get(url.toString()).toString(Charsets.UTF_8)
        val uuid = Regex("""uuid=([A-Za-z0-9_-]+)"""").find(html)?.groupValues?.get(1)
            ?: throw IOException("无法取得微信二维码编号")
        show(get("https://open.weixin.qq.com/connect/qrcode/$uuid", entry))
        val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
        var seen = false
        val status = Regex("""window\.wx_errcode\s*=\s*(\d+);\s*window\.wx_code\s*=\s*'([^']*)'""")
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            val poll = "https://lp.open.weixin.qq.com/connect/l/qrconnect?uuid=$uuid&_=" + System.currentTimeMillis() +
                if (seen) "&last=404" else ""
            val response = try { get(poll, "https://open.weixin.qq.com/") } catch (_: SocketTimeoutException) { continue }
            val match = status.find(response.toString(Charsets.UTF_8)) ?: throw IOException("无法识别微信扫码状态")
            val (code, auth) = match.destructured
            when (code) {
                "408" -> Unit
                "404" -> { seen = true; scanned() }
                "405" -> {
                    if (auth.isBlank()) throw IOException("微信未返回授权码")
                    return withContext(Dispatchers.IO) {
                        qqLoginCredentials(QQCollectionTransport.login("Login", JSONObject().put("code", auth).put("strAppid", appId),
                            JSONObject().put("tmeLoginType", 1)), 1)
                    }
                }
                "402" -> throw LoginQrExpired()
                "403" -> throw IOException("微信已取消登录")
                else -> throw IOException("微信扫码失败（$code）")
            }
        }
        throw LoginQrExpired()
    }

    suspend fun musicApp(show: (ByteArray) -> Unit, scanned: () -> Unit): Map<String, String> {
        val qr = withContext(Dispatchers.IO) {
            QQCollectionTransport.login("CreateQRCode", JSONObject().put("tmeAppID", "qqmusic").put("ct", 11).put("cv", 14090008),
                JSONObject().put("ct", 23).put("cv", 0))
        }
        val id = qr.string("qrcodeID") ?: throw IOException("QQ 音乐未返回二维码编号")
        val image = Base64.getDecoder().decode(qr.optString("qrcode").substringAfterLast(','))
        if (!image.take(8).toByteArray().contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) {
            throw IOException("QQ 音乐二维码图像无效")
        }
        val ttl = qr.optLong("expiresIn", 180).coerceIn(10, 180) * 1000
        return withTimeoutOrNull(ttl) {
            var path = "/ws/handshake"
            var redirects = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val messages = Channel<ByteArray>(capacity = 16)
                val socket = client.newWebSocket(Request.Builder().url("wss://mu.y.qq.com$path")
                    .header("Sec-WebSocket-Protocol", "mqtt").build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(QQMusicMqtt.connect(id).toByteString())
                    }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        if (!messages.trySend(bytes.toByteArray()).isSuccess) webSocket.cancel()
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        messages.close(MqttDisconnected(t))
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        messages.close(MqttDisconnected())
                    }
                })
                try {
                    val reader = QQMusicMqtt.Reader(messages)
                    val handshake = reader.next()
                    if (handshake.type != 2 || handshake.body.size < 3) throw IOException("QQ 音乐 MQTT 握手无效")
                    val reason = handshake.body[1].toInt() and 255
                    if (reason != 0) {
                        val ref = QQMusicMqtt.properties(handshake.body, 2).first["serverReference"]
                        if (reason !in setOf(0x9c, 0x9d) || redirects >= 3 || ref?.matches(Regex("[A-Za-z0-9._:-]+")) != true) {
                            throw IOException("QQ 音乐 App 扫码连接被拒绝（$reason）")
                        }
                        redirects++
                        path = "/ws/handshake/$ref"
                    } else {
                        val result = awaitMusicApp(socket, reader, id, { show(image) }, scanned)
                        return@withTimeoutOrNull result
                    }
                } catch (_: MqttDisconnected) {
                    delay(500)
                } finally {
                    messages.cancel()
                    socket.cancel()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            null
        } ?: throw LoginQrExpired()
    }

    private suspend fun awaitMusicApp(socket: WebSocket, reader: QQMusicMqtt.Reader, id: String, show: () -> Unit,
                                      scanned: () -> Unit): Map<String, String> = coroutineScope {
        if (!socket.send(QQMusicMqtt.subscribe(id).toByteString())) throw MqttDisconnected()
        val keepalive = launch {
            while (true) {
                delay(30_000)
                if (!socket.send(byteArrayOf(-64, 0).toByteString())) throw MqttDisconnected()
            }
        }
        try {
            while (true) {
                val packet = reader.next()
                if (packet.type == 9) {
                    if (packet.body.lastOrNull()?.let { (it.toInt() and 255) < 128 } != true) {
                        throw IOException("QQ 音乐二维码订阅失败")
                    }
                    show()
                } else if (packet.type == 3) {
                    val (type, payload) = QQMusicMqtt.event(packet)
                    when (type) {
                        "scanned" -> scanned()
                        "cookies" -> {
                            val jar = payload.optJSONObject("cookies") ?: throw IOException("QQ 音乐未返回扫码凭证")
                            fun value(name: String) = jar.optJSONObject(name)?.string("value")
                            val musicId = value("qqmusic_uin")?.takeIf { it.matches(Regex("[1-9][0-9]{0,19}")) }
                                ?: throw IOException("QQ 音乐扫码账号无效")
                            val token = value("qqmusic_key")?.takeIf(::qqCookieValue) ?: throw IOException("QQ 音乐扫码凭证无效")
                            return@coroutineScope withContext(Dispatchers.IO) {
                                val params = JSONObject().put("musicid", java.math.BigInteger(musicId)).put("qrCodeID", id).put("token", token)
                                qqLoginCredentials(QQCollectionTransport.login("Login", params, JSONObject().put("tmeLoginType", 6)),
                                    if (value("tmeLoginType") == "1") 1 else 6)
                            }
                        }
                        "timeout" -> throw LoginQrExpired()
                        "canceled" -> throw IOException("已在 QQ 音乐 App 取消登录")
                        "loginFailed" -> throw IOException("QQ 音乐 App 登录失败，请刷新二维码")
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("MQTT login result")
        } finally {
            keepalive.cancel()
        }
    }

    private suspend fun get(url: String, referer: String? = null): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply { referer?.let { header("Referer", it) } }.build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("扫码服务请求失败（HTTP " + response.code + "）")
            response.body?.bytes() ?: throw IOException("扫码服务响应为空")
        }
    }

    private class MqttDisconnected(cause: Throwable? = null) : IOException("QQ 音乐扫码连接已断开", cause)
}

internal object QQMusicMqtt {
    data class Packet(val header: Int, val body: ByteArray) {
        val type get() = header ushr 4
    }

    class Reader(private val messages: Channel<ByteArray>) {
        private var bytes = ByteArray(0)
        suspend fun next(): Packet {
            while (true) {
                val size = variable(bytes, 1)
                if (size != null && bytes.size >= size.first + size.second) {
                    val end = size.first + size.second
                    val packet = Packet(bytes[0].toInt() and 255, bytes.copyOfRange(size.second, end))
                    bytes = bytes.copyOfRange(end, bytes.size)
                    return packet
                }
                val fragment = messages.receive()
                if (fragment.size > 1_048_576 - bytes.size) invalid()
                bytes += fragment
            }
        }
    }

    fun connect(id: String): ByteArray {
        val fields = userProperties("tmeAppID" to "qqmusic", "business" to "management", "hashTag" to id,
            "clientTag" to "management.user", "userID" to id)
        val props = byteArrayOf(0x15) + utf8("pass") + fields
        val client = System.currentTimeMillis().toString() + (1000..9999).random()
        return packet(0x10, utf8("MQTT") + byteArrayOf(5, 2, 0, 45) + length(props.size) + props + utf8(client))
    }

    fun subscribe(id: String): ByteArray {
        val props = userProperties("authorization" to "tmelogin", "pubsub" to "unicast")
        return packet(0x82, byteArrayOf(0, 1) + length(props.size) + props + utf8("management.qrcode_login/$id") + 0.toByte())
    }

    fun event(packet: Packet): Pair<String, JSONObject> {
        val offset = readString(packet.body, 0).second + if (packet.header and 6 == 0) 0 else 2
        val (fields, start) = properties(packet.body, offset)
        val payload = runCatching { JSONObject(packet.body.copyOfRange(start, packet.body.size).toString(Charsets.UTF_8)) }
            .getOrElse { JSONObject() }
        return fields["type"].orEmpty() to payload
    }

    fun properties(bytes: ByteArray, offset: Int): Pair<Map<String, String>, Int> {
        val (count, start) = variable(bytes, offset) ?: invalid()
        val end = start + count
        if (end > bytes.size) invalid()
        var cursor = start
        val result = mutableMapOf<String, String>()
        while (cursor < end) {
            val id = bytes[cursor++].toInt()
            cursor = when (id) {
                0x26 -> {
                    val (key, next) = readString(bytes, cursor)
                    val (value, after) = readString(bytes, next)
                    result[key] = value
                    after
                }
                0x03, 0x08, 0x12, 0x15, 0x1a, 0x1c, 0x1f, 0x09, 0x16 -> {
                    val (value, next) = readString(bytes, cursor)
                    if (id == 0x1c) result["serverReference"] = value
                    next
                }
                0x13, 0x21, 0x22, 0x23 -> cursor + 2
                0x02, 0x11, 0x18, 0x27 -> cursor + 4
                0x01, 0x17, 0x19, 0x24, 0x25, 0x28, 0x29, 0x2a -> cursor + 1
                0x0b -> variable(bytes, cursor)?.second ?: invalid()
                else -> invalid()
            }
            if (cursor > end) invalid()
        }
        return result to end
    }

    private fun readString(bytes: ByteArray, offset: Int): Pair<String, Int> {
        if (offset + 2 > bytes.size) invalid()
        val start = offset + 2
        val end = start + (bytes[offset].toInt() and 255) * 256 + (bytes[offset + 1].toInt() and 255)
        if (end > bytes.size) invalid()
        return bytes.copyOfRange(start, end).toString(Charsets.UTF_8) to end
    }

    private fun variable(bytes: ByteArray, offset: Int): Pair<Int, Int>? {
        var value = 0
        for (index in 0 until 4) {
            val byte = bytes.getOrNull(offset + index)?.toInt() ?: return null
            value = value or ((byte and 127) shl (7 * index))
            if (byte and 128 == 0) return value to (offset + index + 1)
        }
        invalid()
    }

    private fun length(count: Int): ByteArray {
        var remaining = count
        val bytes = ArrayList<Byte>(4)
        do {
            val digit = remaining and 127
            remaining = remaining ushr 7
            bytes += (digit or if (remaining > 0) 128 else 0).toByte()
        } while (remaining > 0)
        return bytes.toByteArray()
    }

    private fun utf8(value: String): ByteArray = value.toByteArray().let { byteArrayOf((it.size ushr 8).toByte(), it.size.toByte()) + it }
    private fun userProperties(vararg fields: Pair<String, String>) =
        fields.fold(ByteArray(0)) { bytes, (key, value) -> bytes + 0x26.toByte() + utf8(key) + utf8(value) }
    private fun packet(header: Int, body: ByteArray) = byteArrayOf(header.toByte()) + length(body.size) + body
    private fun invalid(): Nothing = throw IOException("QQ 音乐 MQTT 数据无效")
}

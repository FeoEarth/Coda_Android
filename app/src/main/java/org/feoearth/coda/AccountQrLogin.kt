package org.feoearth.coda

import android.content.Context
import android.os.SystemClock
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class AccountQrProgress(
    val phase: QrLoginPhase, val message: String, val url: String? = null, val image: ByteArray? = null,
)

internal class AccountQrLogin(private val context: Context, private val foreground: AccountLoginForeground) {
    suspend fun scan(provider: MusicProvider, channel: QQLoginChannel, report: (AccountQrProgress) -> Unit,
        verification: (WebView?) -> Unit = {}): Map<String, String> {
        foreground.awaitActive()
        var url: String? = null
        var image: ByteArray? = null
        val scanner = if (provider == MusicProvider.QQ) channel.scanner else "${provider.label} App"
        fun progress(phase: QrLoginPhase, message: String) = report(AccountQrProgress(phase, message, url, image))
        fun ready() = progress(QrLoginPhase.Waiting, "请用${scanner}扫码")
        fun scanned() = progress(QrLoginPhase.Confirming, "请在${scanner}内确认")
        if (provider == MusicProvider.Qishui) return QishuiQrLogin.login(context, foreground, show = { url = it; ready() },
            status = ::progress, verification = verification)
        if (provider == MusicProvider.QQ && channel != QQLoginChannel.QQ) {
            val show: (ByteArray) -> Unit = { image = it; ready() }
            return if (channel == QQLoginChannel.WeChat) QQAdditionalLogin.wechat(show, ::scanned, foreground)
            else QQAdditionalLogin.musicApp(show, ::scanned, foreground)
        }

        val request: () -> LoginPoll = withContext(Dispatchers.IO) {
            when (provider) {
                MusicProvider.Netease -> {
                    val key = Netease.qrKey()
                    url = Netease.qrUrl(key)
                    val poll: () -> LoginPoll = { Netease.pollLogin(key) }
                    poll
                }
                MusicProvider.QQ -> {
                    val session = QQLogin()
                    image = session.qrImage()
                    session::poll
                }
                MusicProvider.Kugou -> {
                    val key = Kugou.qrKey()
                    url = Kugou.qrUrl(key)
                    val poll: () -> LoginPoll = { Kugou.poll(key) }
                    poll
                }
                MusicProvider.Bodian -> {
                    val key = Bodian.qrKey()
                    url = Bodian.qrUrl(key)
                    val poll: () -> LoginPoll = { Bodian.poll(key) }
                    poll
                }
                MusicProvider.Qishui -> error("Qishui Passport owns its QR flow")
            }
        }
        ready()
        val deadline = SystemClock.elapsedRealtime() + if (provider == MusicProvider.Bodian) 300_000 else 180_000
        var failures = 0
        while (true) {
            foreground.awaitActive()
            if (SystemClock.elapsedRealtime() >= deadline) throw LoginQrExpired()
            val poll = try {
                withContext(Dispatchers.IO) { request() }.also { failures = 0 }
            } catch (error: Exception) {
                if (!error.isTransientLoginNetworkError() || ++failures >= 8) throw error
                foreground.pause(1_000)
                continue
            }
            when (poll.code) {
                800 -> throw LoginQrExpired()
                802 -> scanned()
                803 -> return poll.cookies
            }
            foreground.pause(2_000)
        }
    }
}

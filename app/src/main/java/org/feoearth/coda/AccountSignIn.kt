package org.feoearth.coda

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AccountSignInDialog(model: CodaModel, provider: MusicProvider, addOnly: Boolean = false, dismiss: () -> Unit) {
    val revision = remember { model.accountSignInRevision }
    var selected by remember(provider) { mutableStateOf(provider) }
    var choosing by remember { mutableStateOf(false) }
    LaunchedEffect(model.accountSignInRevision) {
        if (model.accountSignInRevision != revision) dismiss()
    }
    DisposableEffect(selected) {
        val current = selected
        onDispose { model.cancelAccountSignIn(current, adding = true) }
    }
    val verification = model.qishuiVerificationView?.takeIf { selected == MusicProvider.Qishui }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
            .widthIn(max = if (verification == null) 352.dp else 640.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            if (verification != null) {
                Column {
                    AndroidView(factory = { verification }, modifier = Modifier.fillMaxWidth().heightIn(min = 300.dp, max = 560.dp))
                    TextButton(onClick = dismiss) { Text("取消验证") }
                }
            } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box {
                    TextButton(onClick = { choosing = true }) { Text("切换登录平台 · ${selected.label}") }
                    CodaMenu(choosing, { choosing = false }, "登录平台") {
                        model.musicAccounts.directory.order.forEach { choice ->
                            CodaMenuItem(choice.label, selected = choice == selected) {
                                choosing = false
                                selected = choice
                            }
                        }
                    }
                }
                AccountSignInContent(model, selected, onCancel = dismiss, modifier = Modifier.fillMaxWidth(), addOnly = addOnly)
            }
        }
    }
}

@Composable
internal fun AccountSignInContent(
    model: CodaModel, provider: MusicProvider, onCancel: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, addOnly: Boolean = false,
) {
    var channel by remember(provider) { mutableStateOf(QQLoginChannel.QQ) }
    var phoneLogin by remember(provider) { mutableStateOf(false) }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val viewportHeight = minHeight
        Column(Modifier.widthIn(max = 320.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .heightIn(min = viewportHeight).padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("登录${provider.label}", Modifier.semantics { heading() }, fontSize = 22.sp,
                lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            when (provider) {
                MusicProvider.Netease -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        TextButton(enabled = phoneLogin, onClick = {
                            model.cancelAccountSignIn(provider, adding = true)
                            phoneLogin = false
                        }) { Text("扫码登录") }
                        TextButton(enabled = !phoneLogin, onClick = {
                            model.cancelAccountSignIn(provider, adding = true)
                            phoneLogin = true
                        }) { Text("手机号登录") }
                    }
                    if (phoneLogin) NeteasePhoneLogin(model, enabled, addOnly)
                    else QrSignIn(model, provider, enabled, channel, addOnly)
                }
                MusicProvider.QQ -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        QQLoginChannel.entries.forEach { option ->
                            TextButton(enabled = option != channel, onClick = {
                                model.cancelAccountSignIn(provider, adding = true)
                                channel = option
                            }) { Text(option.scanner.removeSuffix(" App"), fontSize = 12.sp) }
                        }
                    }
                    QrSignIn(model, provider, enabled, channel, addOnly)
                }
                else -> QrSignIn(model, provider, enabled, channel, addOnly)
            }
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onCancel, enabled = enabled) {
                Text("取消", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun QrSignIn(model: CodaModel, provider: MusicProvider, enabled: Boolean, channel: QQLoginChannel, addOnly: Boolean) {
    val netease = provider == MusicProvider.Netease
    val account = model.providerAccounts[provider]
    val phase = if (netease) model.neteaseQrPhase else account?.qrPhase ?: QrLoginPhase.Idle
    val qrUrl = if (netease) model.loginUrl else account?.qr
    val qrBytes = account?.qrImage
    val status = if (netease) model.accountStatus else account?.status
    val scanner = if (provider == MusicProvider.QQ) channel.scanner else "${provider.label} App"
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(provider, enabled, channel, addOnly) {
        if (enabled && phase == QrLoginPhase.Idle && (addOnly || model.profileNickname(provider) == null)) {
            model.startQrLogin(provider, channel, addOnly)
        }
    }
    val image = rememberLoginQr(qrUrl, qrBytes)
    val imageFailed = image?.isFailure == true
    val displayPhase = when {
        imageFailed -> QrLoginPhase.Failed
        phase == QrLoginPhase.Waiting && image == null -> QrLoginPhase.Loading
        else -> phase
    }

    Text("使用 $scanner 扫码登录", fontSize = 14.sp, lineHeight = 20.sp,
        color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
    Spacer(Modifier.height(20.dp))
    LoginQrFrame(image?.getOrNull(), displayPhase, "${provider.label}登录二维码")
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 68.dp)
        .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        when (displayPhase) {
            QrLoginPhase.Idle, QrLoginPhase.Loading -> SignInNote("正在获取二维码…")
            QrLoginPhase.Waiting -> if (netease) {
                SignInNote("只有一台设备？可截图二维码，在网易云音乐 App 的扫一扫中选择相册识别。")
            } else {
                SignInNote("扫码后，请在 $scanner 内确认登录。")
            }
            QrLoginPhase.Confirming -> SignInNote("请在 $scanner 内确认登录。")
            QrLoginPhase.Expired, QrLoginPhase.Failed -> {
                val message = when {
                    displayPhase == QrLoginPhase.Expired -> "二维码已失效"
                    imageFailed -> "无法显示二维码"
                    else -> status ?: "扫码登录失败"
                }
                SignInNote(message, color = colors.error)
                TextButton(onClick = { model.startQrLogin(provider, channel, addOnly) }, enabled = enabled) { Text("刷新二维码") }
            }
        }
    }
}

@Composable
private fun NeteasePhoneLogin(model: CodaModel, enabled: Boolean, addOnly: Boolean) {
    var country by remember { mutableStateOf("86") }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var remaining by remember { mutableStateOf(0) }
    LaunchedEffect(model.neteaseSmsSentAt) {
        if (model.neteaseSmsSentAt == 0L) return@LaunchedEffect
        do {
            val elapsed = android.os.SystemClock.elapsedRealtime() - model.neteaseSmsSentAt
            remaining = ((60_999 - elapsed) / 1_000).coerceAtLeast(0).toInt()
            if (remaining > 0) kotlinx.coroutines.delay(1_000)
        } while (remaining > 0)
    }
    val ready = enabled && !model.loginWorking
    val valid = country.isNotBlank() && phone.length >= 5
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(country, { country = it.filter(Char::isDigit).take(4) }, Modifier.width(74.dp), label = { Text("区号") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            OutlinedTextField(phone, { phone = it.filter(Char::isDigit).take(16) }, Modifier.weight(1f), label = { Text("手机号") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), singleLine = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(8) }, Modifier.weight(1f), label = { Text("验证码") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true)
            TextButton(enabled = ready && valid && remaining == 0, onClick = { model.sendNeteaseSms(phone, country) }) {
                Text(if (remaining > 0) "${remaining}s 后重发" else "发送验证码")
            }
        }
        model.accountStatus?.let { SignInNote(it) }
        Button(onClick = { model.loginNeteaseSms(phone, country, code, addOnly) }, enabled = ready && valid && code.length >= 4,
            modifier = Modifier.align(Alignment.CenterHorizontally), colors = ButtonDefaults.buttonColors(containerColor = CodaRed)) {
            Text(if (model.loginWorking) "请稍候" else "登录")
        }
    }
}

@Composable
private fun LoginQrFrame(bitmap: ImageBitmap?, phase: QrLoginPhase, description: String) {
    // The upstream QR frame has a 208pt surface and a centered 180pt code.
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val side = minOf(208.dp, maxWidth)
        val shape = RoundedCornerShape(14.dp)
        Box(Modifier.size(side).shadow(10.dp, shape).background(Color.White, shape), contentAlignment = Alignment.Center) {
            val confirming = phase == QrLoginPhase.Confirming
            if (bitmap != null) {
                Image(bitmap, if (confirming) null else description, Modifier.size(side * (180f / 208f))
                    .then(if (confirming) Modifier.blur(3.dp) else Modifier),
                    alpha = if (confirming) .18f else 1f, filterQuality = FilterQuality.None)
            }
            when (phase) {
                QrLoginPhase.Idle, QrLoginPhase.Loading -> CircularProgressIndicator(Modifier.size(27.dp),
                    color = CodaRed, strokeWidth = 2.5.dp)
                QrLoginPhase.Confirming -> Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Check, null, Modifier.size(34.dp), tint = Color(0xFF248153))
                    Text("已扫码", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF232325))
                }
                QrLoginPhase.Expired -> Icon(Icons.Default.Refresh, null, Modifier.size(32.dp), tint = CodaRed)
                QrLoginPhase.Failed -> Icon(Icons.Default.Info, null, Modifier.size(30.dp), tint = CodaRed)
                QrLoginPhase.Waiting -> Unit
            }
        }
    }
}

@Composable
private fun SignInNote(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, fontSize = 13.sp, lineHeight = 19.sp, color = color, textAlign = TextAlign.Center)
}

@Composable
private fun rememberLoginQr(url: String?, bytes: ByteArray?): Result<ImageBitmap>? {
    if (url == null && bytes == null) return null
    return key(url, bytes) {
        val decoded by produceState<Result<ImageBitmap>?>(null) {
            value = withContext(Dispatchers.Default) {
                runCatching {
                    if (bytes != null) {
                        requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()
                    } else {
                        val matrix = QRCodeWriter().encode(requireNotNull(url), BarcodeFormat.QR_CODE, 0, 0)
                        val width = matrix.width
                        val height = matrix.height
                        val pixels = IntArray(width * height) { index ->
                            if (matrix.get(index % width, index / width)) android.graphics.Color.BLACK
                            else android.graphics.Color.WHITE
                        }
                        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
                    }
                }
            }
        }
        decoded
    }
}

package org.feoearth.coda

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
internal fun AccountSignInDialog(model: CodaModel, provider: MusicProvider, dismiss: () -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(horizontal = 20.dp, vertical = 16.dp).widthIn(max = 352.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            AccountSignInContent(model, provider, onCancel = dismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun AccountSignInContent(
    model: CodaModel, provider: MusicProvider, onCancel: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val viewportHeight = minHeight
        Column(Modifier.widthIn(max = 320.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .heightIn(min = viewportHeight).padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("登录${provider.label}", Modifier.semantics { heading() }, fontSize = 22.sp,
                lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            if (provider == MusicProvider.Qishui) {
                QishuiImport(model, enabled)
            } else {
                QrSignIn(model, provider, enabled)
            }
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onCancel, enabled = enabled) {
                Text("取消", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun QrSignIn(model: CodaModel, provider: MusicProvider, enabled: Boolean) {
    val netease = provider == MusicProvider.Netease
    val account = model.providerAccounts[provider]
    val phase = if (netease) model.neteaseQrPhase else account?.qrPhase ?: QrLoginPhase.Idle
    val qrUrl = if (netease) model.loginUrl else account?.qr
    val qrBytes = account?.qrImage
    val status = if (netease) model.accountStatus else account?.status
    val scanner = if (provider == MusicProvider.QQ) "QQ App" else "${provider.label} App"
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(provider, enabled) {
        if (enabled && phase == QrLoginPhase.Idle && model.profileNickname(provider) == null) {
            model.startQrLogin(provider)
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
                TextButton(onClick = { model.startQrLogin(provider) }, enabled = enabled) { Text("刷新二维码") }
            }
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
private fun QishuiImport(model: CodaModel, enabled: Boolean) {
    val context = LocalContext.current
    val account = model.providerAccounts[MusicProvider.Qishui]
    val working = account?.working == true
    Spacer(Modifier.height(10.dp))
    Icon(PlayerIcons.AddAccount, null, Modifier.size(42.dp), tint = CodaRed)
    Spacer(Modifier.height(16.dp))
    SignInNote("在已登录汽水音乐的 Coda 设备上导出登录数据，再复制到本机剪贴板。")
    Spacer(Modifier.height(14.dp))
    Button(onClick = {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val data = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
        model.importQishuiTransfer(data)
    }, enabled = enabled && !working, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = CodaRed, contentColor = Color.White)) {
        Text("从剪贴板导入")
    }
    account?.status?.let { status ->
        Box(Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            SignInNote(status, color = if (working) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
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

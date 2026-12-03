package org.feoearth.coda

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSettings(
    model: CodaModel, wide: Boolean, selectProvider: (MusicProvider) -> Unit, manageAccount: (MusicProvider) -> Unit,
    openDownloads: () -> Unit, dismiss: () -> Unit,
) {
    var showSync by rememberSaveable { mutableStateOf(false) }
    var showDisclaimer by rememberSaveable { mutableStateOf(false) }
    val form: @Composable (Modifier, Dp) -> Unit = { modifier, inset ->
        CodaMenuHost(modifier.fillMaxWidth()) {
            SettingsForm(model, selectProvider, manageAccount, openDownloads, { showSync = true },
                { showDisclaimer = true }, Modifier, inset)
        }
    }
    if (wide) {
        AlertDialog(
            onDismissRequest = dismiss, title = { Text("设置") },
            text = { form(Modifier.heightIn(max = 520.dp), 0.dp) },
            confirmButton = { TextButton(onClick = dismiss) { Text("完成") } },
        )
    } else {
        ModalBottomSheet(
            onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.94f)) {
                Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text("设置", Modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.CenterEnd)) {
                        Text("完成", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                form(Modifier.weight(1f), 20.dp)
            }
        }
    }
    if (showSync) HandoffSettings(model) { showSync = false }
    if (showDisclaimer) DisclaimerDialog { showDisclaimer = false }
}

@Composable
private fun SettingsForm(
    model: CodaModel, selectProvider: (MusicProvider) -> Unit, manageAccount: (MusicProvider) -> Unit,
    openDownloads: () -> Unit, openSync: () -> Unit, openDisclaimer: () -> Unit, modifier: Modifier, inset: Dp,
) {
    LazyColumn(
        modifier.fillMaxWidth(), contentPadding = PaddingValues(start = inset, end = inset, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "accounts") {
            SettingsSection("账号管理") {
                MusicAccountCards(model, selectProvider, manageAccount)
                SettingsDivider()
                var adding by remember { mutableStateOf(false) }
                val availableProviders = MusicProvider.entries.filter { model.profileNickname(it) == null }
                Box {
                    SettingsLine("添加账号", enabled = availableProviders.isNotEmpty(), action = { adding = true })
                    CodaMenu(adding, { adding = false }, "添加账号", anchorVisible = availableProviders.isNotEmpty()) {
                        availableProviders.forEach { provider ->
                            CodaMenuItem(provider.label) {
                                adding = false
                                manageAccount(provider)
                            }
                        }
                    }
                }
            }
        }
        item(key = "sources") { CustomSourcesSection(model) }
        item(key = "general") {
            SettingsSection("杂项") {
                SettingsToggle("播放页常亮", model.stayAwake, model::changeStayAwake,
                    subtitle = "停留在播放页时屏幕不会自动锁定")
                SettingsDivider()
                SettingsToggle("允许与其他应用同时播放", model.mixAudio, model::changeMixAudio)
            }
        }
        item(key = "storage") { StorageSettingsSection(openDownloads) }
        item(key = "sync") { SettingsSection("同步") { SettingsLine("跨设备接续", action = openSync) } }
        item(key = "playback") { PlaybackSettingsSection(model) }
        item(key = "about") { AboutSettingsSection(openDisclaimer) }
    }
}

@Composable
private fun CustomSourcesSection(model: CodaModel) {
    val pickSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::importCustomFile)
    var editingLink by rememberSaveable { mutableStateOf(false) }
    var url by rememberSaveable { mutableStateOf("") }
    SettingsSection("自定义音源") {
        if (model.customAvailable) {
            SettingsToggle("启用音源", model.customEnabled, model::changeCustomSource, enabled = !model.customWorking)
            SettingsDivider()
        }
        SettingsLine("从文件导入", enabled = !model.customWorking, action = { pickSource.launch(arrayOf("*/*")) })
        SettingsDivider()
        SettingsLine("从链接导入", enabled = !model.customWorking, action = {
            url = ""
            editingLink = true
        })
        if (model.customAvailable) {
            SettingsDivider()
            SettingsLine("移除音源", enabled = !model.customWorking, action = model::removeCustomSource)
        }
        if (model.customWorking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        model.customError?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        }
    }
    if (editingLink) AlertDialog(
        onDismissRequest = { editingLink = false },
        title = { Text("从链接导入音源") },
        text = { OutlinedTextField(url, { if (it.length <= 2048) url = it }, label = { Text("HTTPS 音源链接") }, singleLine = true) },
        confirmButton = {
            TextButton(enabled = url.isNotBlank() && !model.customWorking, onClick = {
                editingLink = false
                model.importCustomUrl(url)
            }) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = { editingLink = false }) { Text("取消") } },
    )
}

@Composable
internal fun rememberSleepTimerRemaining(deadline: Long): Long {
    var remaining by remember(deadline) {
        mutableLongStateOf((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }
    LaunchedEffect(deadline) {
        while (remaining > 0) {
            delay(minOf(remaining, 1_000))
            remaining = (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
        }
    }
    return remaining
}

@Composable
private fun PlaybackSettingsSection(model: CodaModel) {
    val remaining = rememberSleepTimerRemaining(model.sleepDeadline)
    SettingsSection("播放设置") {
        var qualityMenu by remember { mutableStateOf(false) }
        Box {
            SettingsLine("播放音质偏好", model.audioQuality.label, action = { qualityMenu = true })
            AudioQualityMenu(model, qualityMenu, onDismissRequest = { qualityMenu = false })
        }
        SettingsDivider()
        SettingsToggle("官方音源失败时尝试其他平台", model.alternateStreams, model::changeAlternateStreams)
        SettingsDivider()
        SettingsToggle("显示歌词翻译", model.showTranslation, model::changeLyricTranslation)
        SettingsDivider()
        SettingsToggle("显示罗马音", model.showRomanization, model::changeLyricRomanization)
        SettingsDivider()
        SettingsLine("定时停止", timeText(remaining).takeIf { remaining > 0 })
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (minutes in listOf(15, 30, 60)) {
                OutlinedButton(onClick = { model.setSleepTimer(minutes) }) { Text("${minutes} 分钟") }
            }
            if (remaining > 0) TextButton(onClick = { model.setSleepTimer(0) }) { Text("取消定时") }
        }
    }
}

@Composable
private fun AboutSettingsSection(openDisclaimer: () -> Unit) {
    val context = LocalContext.current
    val info = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    val links = LocalUriHandler.current
    val repository = "https://github.com/FeoEarth/Coda_Android"
    fun openLink(path: String = "") {
        try {
            links.openUri("$repository$path")
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
        }
    }
    SettingsSection("关于") {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.coda_icon), null, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
            Text("Coda", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        SettingsDivider()
        SettingsLine("版本", info.versionName)
        SettingsDivider()
        SettingsLine("构建号", PackageInfoCompat.getLongVersionCode(info).toString())
        SettingsDivider()
        SettingsLine("GitHub 仓库", action = { openLink() })
        SettingsDivider()
        SettingsLine("问题反馈", action = { openLink("/issues") })
        SettingsDivider()
        SettingsLine("版本发布", action = { openLink("/releases") })
        SettingsDivider()
        SettingsLine("开源许可与致谢", action = { openLink("/tree/HEAD/ThirdPartyNotices") })
        SettingsDivider()
        SettingsLine("查看完整免责声明", action = openDisclaimer)
    }
}

@Composable
internal fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(horizontal = 16.dp).semantics { heading() },
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
internal fun SettingsLine(title: String, value: String? = null, enabled: Boolean = true, action: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().then(if (action == null) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = action))
            .heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, Modifier.weight(1f), fontSize = 17.sp, color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .4f))
        if (value != null) Text(value, fontSize = 15.sp, color = colors.onSurfaceVariant)
        if (action != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
            Modifier.size(16.dp), tint = colors.onSurfaceVariant.copy(alpha = .56f))
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(start = 16.dp), thickness = Dp.Hairline)
}

@Composable
private fun SettingsToggle(
    title: String, checked: Boolean, change: (Boolean) -> Unit, subtitle: String? = null, enabled: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
            .heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 17.sp)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

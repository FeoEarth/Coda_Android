package org.feoearth.coda

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

private enum class SettingsPage(val title: String) {
    Overview("设置"), Playback("播放设置"), Sync("跨设备接续"), Licenses("开源许可与致谢")
}

@Composable
internal fun AppSettings(
    model: CodaModel, wide: Boolean, selectProvider: (MusicProvider) -> Unit, manageAccount: (MusicProvider) -> Unit,
    openDownloads: () -> Unit, dismiss: () -> Unit, bottom: Dp = 0.dp,
    backEnabled: Boolean = true,
) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.Overview) }
    val pageStates = rememberSaveableStateHolder()
    var showDisclaimer by rememberSaveable { mutableStateOf(false) }
    val pickSyncFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::connectHandoff)
    val chooseSyncFolder = { pickSyncFolder.launch(null) }
    val navigateBack = { page = SettingsPage.Overview }
    val close = { if (page == SettingsPage.Overview) dismiss() else navigateBack() }
    val background = settingsBackground(wide)
    val cardColor = settingsCardColor(wide)

    val content: @Composable () -> Unit = {
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
        Column(Modifier.fillMaxSize()) {
            SettingsToolbar(page, wide, navigateBack, dismiss)
            AnimatedContent(page, Modifier.weight(1f).fillMaxWidth(), transitionSpec = {
                if (targetState != SettingsPage.Overview) {
                    slideInHorizontally(tween(265)) { it * direction } togetherWith
                        slideOutHorizontally(tween(265)) { -it * direction / 4 }
                } else {
                    (slideInHorizontally(tween(245)) { -it * direction / 4 } togetherWith
                        slideOutHorizontally(tween(245)) { it * direction }).apply { targetContentZIndex = -1f }
                }
            }, label = "Settings navigation") { destination ->
                pageStates.SaveableStateProvider(destination.name) {
                    val inset = if (wide) 24.dp else 20.dp
                    val semantics = if (destination == page) Modifier else Modifier.clearAndSetSemantics {}
                    SettingsList(semantics.background(background), inset, bottom) {
                        when (destination) {
                            SettingsPage.Overview -> settingsOverview(
                                model, selectProvider, manageAccount, openDownloads, chooseSyncFolder,
                                openPlayback = { page = SettingsPage.Playback },
                                openSync = { page = SettingsPage.Sync },
                                openLicenses = { page = SettingsPage.Licenses },
                                openDisclaimer = { showDisclaimer = true },
                            )
                            SettingsPage.Playback -> item { PlaybackSettingsSection(model) }
                            SettingsPage.Sync -> item { HandoffSettingsContent(model, chooseSyncFolder) }
                            SettingsPage.Licenses -> item { SettingsLicenses() }
                        }
                    }
                }
            }
        }
    }

    CompositionLocalProvider(LocalSettingsCardColor provides cardColor) {
        if (wide) {
            BackHandler(enabled = page != SettingsPage.Overview && backEnabled, onBack = navigateBack)
            Box(Modifier.fillMaxSize().background(background).statusBarsPadding().imePadding()) { content() }
        } else {
            SettingsSheet(background, page == SettingsPage.Overview, close, content)
        }
    }
    if (showDisclaimer) DisclaimerDialog { showDisclaimer = false }
}

@Composable
private fun SettingsSheet(
    background: Color, atRoot: Boolean, dismiss: () -> Unit, content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(
        dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        GlassDialogMetrics()
        BoxWithConstraints(Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
            val height = maxHeight * .97f
            val density = LocalDensity.current
            val heightPx = with(density) { height.toPx() }
            val headerPx = with(density) { 56.dp.toPx() }
            val threshold = minOf(with(density) { 108.dp.toPx() }, heightPx / 3f)
            var drag by remember { mutableFloatStateOf(0f) }
            var dragging by remember { mutableStateOf(false) }
            var closing by remember { mutableStateOf(false) }
            val offset = animateFloatAsState(
                targetValue = when {
                    closing -> heightPx
                    dragging -> drag
                    else -> 0f
                },
                animationSpec = if (dragging) snap() else tween(205),
                label = "Settings sheet drag",
                finishedListener = { if (closing) dismiss() },
            )
            Box(Modifier.align(Alignment.BottomCenter).widthIn(max = 600.dp).fillMaxWidth().height(height)
                .playerVerticalDrag(
                    enabled = atRoot && !closing, direction = 1, acceptDown = { it.y <= headerPx },
                    onDrag = { dragging = true; drag = it.coerceIn(0f, heightPx) },
                    onEnd = { distance, velocity ->
                        dragging = false
                        closing = distance > 0f && (distance >= threshold || distance + velocity * .12f >= threshold * 1.4f)
                    },
                    onCancel = { dragging = false },
                )) {
                Surface(Modifier.fillMaxSize().graphicsLayer { translationY = offset.value }
                    .semantics { paneTitle = "设置" },
                    shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp), color = background,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    val messages = remember { SnackbarHostState() }
                    CodaMenuHost(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                        captureContents = false) {
                        CompositionLocalProvider(LocalCodaToasts provides messages) {
                            Box(Modifier.fillMaxSize().glassSource(codaMenuIsOpen() || messages.currentSnackbarData != null)) { content() }
                            GlassToastHost(messages, Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsToolbar(page: SettingsPage, wide: Boolean, back: () -> Unit, dismiss: () -> Unit) {
    val title = Modifier.semantics { heading() }
    val colors = MaterialTheme.colorScheme
    if (wide) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (page != SettingsPage.Overview) CompatibleGlassSurface(interactive = true) {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回设置", tint = colors.primary) }
            }
            Text(page.title, title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        }
    } else {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(66.dp)) {
                if (page != SettingsPage.Overview) CompatibleGlassSurface(interactive = true) {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回设置", tint = colors.primary) }
                }
            }
            Text(page.title, title.weight(1f), fontSize = 17.sp, lineHeight = 23.sp,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            CompatibleGlassSurface(interactive = true) {
                TextButton(onClick = dismiss, modifier = Modifier.width(66.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("完成", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun SettingsList(modifier: Modifier, inset: Dp, bottom: Dp, content: LazyListScope.() -> Unit) {
    LazyColumn(modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = inset, end = inset, top = 12.dp, bottom = bottom + 24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp), content = content,
    )
}

private fun LazyListScope.settingsOverview(
    model: CodaModel, selectProvider: (MusicProvider) -> Unit, manageAccount: (MusicProvider) -> Unit,
    openDownloads: () -> Unit, chooseSyncFolder: () -> Unit, openPlayback: () -> Unit, openSync: () -> Unit,
    openLicenses: () -> Unit, openDisclaimer: () -> Unit,
) {
    item(key = "accounts") { SettingsAccounts(model, selectProvider, manageAccount) }
    item(key = "sources") { CustomSourcesSection(model) }
    item(key = "general") {
        SettingsSection("杂项") {
            SettingsToggle("播放页常亮", model.stayAwake, model::changeStayAwake,
                subtitle = "停留在播放页时屏幕不会自动锁定")
            SettingsDivider()
            SettingsToggle("允许与其他应用同时播放", model.mixAudio, model::changeMixAudio)
            SettingsDivider()
            SettingsLine("播放设置", kind = SettingsRowKind.Page, action = openPlayback)
        }
    }
    item(key = "storage") { StorageSettingsSection(openDownloads) }
    item(key = "appearance") { GlassAppearanceSettings() }
    if (model.selectedProvider == MusicProvider.Netease || model.handoffConnected) {
        item(key = "sync") { HandoffSettingsSection(model, chooseSyncFolder, openSync) }
    }
    item(key = "about") { AboutSettingsSection(model, openLicenses, openDisclaimer) }
}

@Composable
private fun GlassAppearanceSettings() {
    val controller = LocalGlassController.current ?: return
    val runtime = controller.runtime
    var choosing by remember { mutableStateOf(false) }
    SettingsSection("外观") {
        Box {
            SettingsLine("Liquid Glass", runtime.mode.title, action = { choosing = true })
            CodaMenu(choosing, { choosing = false }, "Liquid Glass", width = 206.dp) {
                for (mode in GlassMode.entries) CodaMenuItem(mode.title, selected = runtime.mode == mode) {
                    choosing = false
                    controller.setMode(mode)
                }
            }
        }
        SettingsDivider()
        SettingsLine(runtime.tier.title, subtitle = runtime.reason)
        SettingsDivider()
        SettingsToggle("减少透明度", runtime.reduceTransparency, controller::setReduceTransparency)
        LocalFluidBackgroundSettings.current?.let { fluid ->
            var choosingBackground by remember { mutableStateOf(false) }
            SettingsDivider()
            Box {
                SettingsLine("播放器动态背景", fluid.mode.title, action = { choosingBackground = true })
                CodaMenu(choosingBackground, { choosingBackground = false }, "播放器动态背景", width = 206.dp) {
                    for (mode in FluidBackgroundMode.entries) CodaMenuItem(mode.title, selected = fluid.mode == mode) {
                        choosingBackground = false
                        fluid.select(mode)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsAccounts(
    model: CodaModel, selectProvider: (MusicProvider) -> Unit, manageAccount: (MusicProvider) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val saved = model.savedMusicAccounts
    LaunchedEffect(model, saved) { model.refreshSavedAccountStatuses(saved) }
    SettingsSection("账号管理") {
        var adding by remember { mutableStateOf(false) }
        var addingProvider by rememberSaveable { mutableStateOf<MusicProvider?>(null) }
        var removingAccount by remember { mutableStateOf<SavedMusicAccount?>(null) }
        val managed = listOf(MusicProvider.Netease, MusicProvider.QQ)
        MusicAccountCards(model, selectProvider, manageAccount, remove = { removingAccount = it })
        SettingsDivider()
        if (saved.any { it.provider == model.selectedProvider && it.active }) {
            SettingsLine("以游客身份浏览", action = { model.switchMusicAccount(model.selectedProvider, null) })
            SettingsDivider()
        }
        val available = MusicProvider.entries.filter { it in managed || model.profileNickname(it) == null }
        Box {
            SettingsLine("添加账号", icon = PlayerIcons.AddAccount, enabled = available.isNotEmpty(), accent = true,
                trailing = { SettingsMenuArrow() }, action = { adding = true })
            CodaMenu(adding, { adding = false }, "添加账号", anchorVisible = available.isNotEmpty()) {
                available.forEach { provider ->
                    CodaMenuItem(provider.label) {
                        adding = false
                        if (provider in managed) addingProvider = provider else manageAccount(provider)
                    }
                }
            }
        }
        SettingsDivider(withIcon = true)
        SettingsLine("导出登录数据到剪贴板", icon = SettingsIcons.Document, enabled = !model.transferringAccounts && saved.isNotEmpty(),
            accent = true, action = {
                model.exportMusicAccounts { data ->
                    val item = ClipData.newPlainText("Coda 登录数据", data)
                    item.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    clipboard.setPrimaryClip(item)
                }
            })
        SettingsDivider(withIcon = true)
        SettingsLine("从剪贴板导入登录数据", icon = SettingsIcons.Import, enabled = !model.transferringAccounts,
            accent = true, subtitle = model.accountTransferStatus, action = {
                model.importMusicAccounts(clipboard.primaryClip?.getItemAt(0)?.text)
            })
        if (MusicProvider.Qishui in available) {
            SettingsDivider(withIcon = true)
            SettingsLine("导入汽水音乐登录数据", icon = SettingsIcons.Import, accent = true,
                action = { manageAccount(MusicProvider.Qishui) })
        }
        addingProvider?.let { provider ->
            AccountSignInDialog(model, provider, addOnly = true) {
                model.cancelAccountSignIn(provider, adding = true)
                addingProvider = null
            }
        }
        removingAccount?.let { item ->
            AlertDialog(onDismissRequest = { removingAccount = null }, title = { Text("移除${item.nickname}？") },
                text = { Text("将清除这台设备上保存的${item.provider.label}登录数据。") },
                confirmButton = { TextButton(onClick = { model.removeSavedMusicAccount(item); removingAccount = null }) { Text("移除") } },
                dismissButton = { TextButton(onClick = { removingAccount = null }) { Text("取消") } },
                icon = { Icon(SettingsIcons.Remove, null) })
        }
    }
}

@Composable
private fun CustomSourcesSection(model: CodaModel) {
    val pickSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::importCustomFile)
    var editingLink by rememberSaveable { mutableStateOf(false) }
    var url by rememberSaveable { mutableStateOf("") }
    var confirmRemoval by rememberSaveable { mutableStateOf(false) }
    SettingsSection("自定义音源") {
        if (model.customAvailable) {
            SettingsToggle("LX 自定义音源", model.customEnabled, model::changeCustomSource, icon = SettingsIcons.Code,
                enabled = !model.customWorking)
            SettingsDivider(withIcon = true)
        }
        SettingsLine("从文件导入", icon = SettingsIcons.FileAdd, enabled = !model.customWorking, accent = true,
            action = { pickSource.launch(arrayOf("*/*")) })
        SettingsDivider(withIcon = true)
        SettingsLine("从链接导入", icon = SettingsIcons.LinkAdd, enabled = !model.customWorking, accent = true, action = {
            url = ""
            editingLink = true
        })
        if (model.customAvailable) {
            SettingsDivider(withIcon = true)
            SettingsLine("移除音源", icon = SettingsIcons.Remove, enabled = !model.customWorking, accent = true,
                action = { confirmRemoval = true })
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
    if (confirmRemoval) AlertDialog(
        onDismissRequest = { confirmRemoval = false }, title = { Text("移除自定义音源？") },
        confirmButton = { TextButton(onClick = {
            confirmRemoval = false
            model.removeCustomSource()
        }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("取消") } },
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
    val report = rememberCodaToast()
    val pickLyricFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        model.lyricFiles.authorize(uri, report)
    }
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsSection("播放") {
            var qualityMenu by remember { mutableStateOf(false) }
            Box {
                SettingsLine("播放音质偏好", if (model.alwaysHighestQuality) "总是最高" else model.audioQuality.label,
                    trailing = { SettingsMenuArrow() },
                    action = { qualityMenu = true })
                AudioQualityMenu(model, qualityMenu, onDismissRequest = { qualityMenu = false })
            }
            SettingsDivider()
            SettingsToggle("官方音源失败时尝试其他平台", model.alternateStreams, model::changeAlternateStreams)
            SettingsDivider()
            Box {
                val remaining = rememberSleepTimerRemaining(model.sleepDeadline)
                var timerMenu by remember { mutableStateOf(false) }
                SettingsLine("定时停止", if (remaining > 0) timeText(remaining) else "关闭",
                    trailing = { SettingsMenuArrow() }, action = { timerMenu = true })
                CodaMenu(timerMenu, { timerMenu = false }, "定时停止", width = 174.dp) {
                    for (minutes in listOf(15, 30, 60)) {
                        CodaMenuItem("$minutes 分钟", icon = PlayerIcons.Clock) {
                            timerMenu = false
                            model.setSleepTimer(minutes)
                        }
                    }
                    if (remaining > 0) {
                        CodaMenuDivider()
                        CodaMenuItem("取消定时") {
                            timerMenu = false
                            model.setSleepTimer(0)
                        }
                    }
                }
            }
        }
        SettingsSection("歌词") {
            SettingsToggle("显示歌词翻译", model.showTranslation, model::changeLyricTranslation)
            SettingsDivider()
            SettingsToggle("显示罗马音", model.showRomanization, model::changeLyricRomanization)
            SettingsDivider()
            SettingsToggle("为本地音乐自动联网匹配歌词", model.lyricsStore.localNetwork, model.lyricsStore::changeLocalNetwork)
            SettingsDivider()
            SettingsLine("同名歌词文件目录", if (model.lyricsStore.folder == null) "授权音频所在目录" else "已授权",
                kind = SettingsRowKind.Page, action = { pickLyricFolder.launch(null) })
        }
    }
}

@Composable
private fun SettingsMenuArrow() {
    Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

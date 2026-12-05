// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable
internal fun PlaybackSourcePicker(
    controls: PlaybackSourceControls, track: Track, quality: PlaybackQualityState, platforms: Boolean,
    preference: PlaybackPreference, onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val report = rememberCodaToast()
    val auto by controls.automatic.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf<PlaybackSelection?>(null) }
    val query by produceState<SourceInspection>(SourceInspection.Loading, track.id, revision) {
        value = SourceInspection.Loading
        value = controls.options(track, platforms)?.let(SourceInspection::Ready) ?: SourceInspection.Failed
    }
    val actual = quality.resource
    fun isPlaying(option: PlaybackSourceOption): Boolean = when (val choice = option.selection) {
        is PlaybackSelection.Platform -> actual?.platform == choice.provider &&
            (platforms || actual.scriptId == null && (choice.quality == null || actual.quality?.quality == choice.quality))
        is PlaybackSelection.Script -> actual?.scriptId == choice.id
    }
    fun choose(option: PlaybackSourceOption) {
        if (isPlaying(option) || choosing != null) return
        choosing = option.selection
        scope.launch {
            try {
                controls.switch(track, option.selection, preference)?.let(report)
            } finally {
                choosing = null
            }
        }
    }
    val busy = quality.switching || choosing != null
    val inspection = query
    val options = (inspection as? SourceInspection.Ready)?.options.orEmpty()
    val official = options.filter { it.selection is PlaybackSelection.Platform }
    val best = bestPlaybackSource(options)
    GlassPlaylistWindow(if (platforms) "播放平台" else "音源优选", onDismiss,
        actions = {
            TextButton(enabled = inspection != SourceInspection.Loading && !busy, onClick = { revision++ }) { Text("重新查询") }
            TextButton(onClick = onDismiss) { Text("完成") }
        },
    ) {
        Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val currentSource = when {
            actual?.local == true -> "已下载的文件"
            actual?.scriptId != null -> options.firstOrNull { (it.selection as? PlaybackSelection.Script)?.id == actual.scriptId }?.title
            else -> actual?.platform?.label
        }
        val currentDetail = listOfNotNull(currentSource, actual?.quality?.let(PlayerQuality::label)).joinToString(" · ")
        if (currentDetail.isNotBlank()) Text("当前 · $currentDetail", style = MaterialTheme.typography.bodySmall)
        if (!platforms) {
            SettingsToggle("播放时自动优选", auto, controls::setAutomatic)
            CodaMenuItem("切换到最佳音源", subtitle = when {
                inspection == SourceInspection.Loading -> "正在查询音源"
                best != null -> listOfNotNull(best.title, best.facts?.quality?.let(PlayerQuality::label)).distinct().joinToString(" · ")
                else -> "没有可用的音源"
            }, enabled = best != null && !isPlaying(best) && !busy) { best?.let(::choose) }
        }
        if (inspection == SourceInspection.Loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        quality.sourceFailure?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (track.playbackProvider == MusicProvider.Qishui || actual?.platform == MusicProvider.Qishui ||
            options.any { (it.selection as? PlaybackSelection.Platform)?.provider == MusicProvider.Qishui }) {
            QishuiAccountPermissionLink(Qishui.credentials["userid"]) { revision++ }
        }
        if (inspection == SourceInspection.Failed) Text("无法查询当前歌曲", style = MaterialTheme.typography.bodySmall)
        if (inspection is SourceInspection.Ready) Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) {
            if (options.isEmpty()) Text(if (platforms) "没有可切换平台" else "没有可切换音源")
            options.forEachIndexed { index, option ->
                if (!platforms && (index == 0 || index == official.size)) {
                    val title = if (option.selection is PlaybackSelection.Platform) "官方音源 · ${option.selection.provider.label}" else "自定义音源"
                    Text(title, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
                }
                val selected = isPlaying(option)
                val facts = if (selected) actual ?: option.facts else option.facts
                val subtitle = option.error ?: listOfNotNull(
                    facts?.quality?.let(PlayerQuality::label)?.takeIf { it != option.title },
                    facts?.mime?.substringAfterLast('/')?.uppercase(java.util.Locale.ROOT),
                    facts?.bytes?.let { Formatter.formatShortFileSize(context, it) },
                    facts?.responseMs?.let { "$it ms" },
                    when {
                        facts?.preview == true -> "试听片段"
                        !platforms && option == best -> "最佳音源"
                        facts?.local == true -> "本地文件"
                        facts?.cached == true -> "已缓存"
                        else -> null
                    },
                ).joinToString(" · ")
                CodaMenuItem(option.title, selected = selected, subtitle = subtitle,
                    enabled = option.error == null && !busy) { choose(option) }
            }
        }
    }
}

private sealed interface SourceInspection {
    data object Loading : SourceInspection
    data object Failed : SourceInspection
    data class Ready(val options: List<PlaybackSourceOption>) : SourceInspection
}

@Composable
internal fun CustomSourcesSection(sources: LxSource, controls: PlaybackSourceControls) {
    val items by sources.sources.collectAsState()
    val pending by sources.pendingOrigins.collectAsState()
    val auto by controls.automatic.collectAsState()
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<CustomAudioSource?>(null) }
    var grant by remember { mutableStateOf<Pair<CustomAudioSource, String>?>(null) }
    fun importFile(action: () -> Unit) {
        if (working) return
        working = true
        error = null
        scope.launch {
            try {
                runInterruptible(Dispatchers.IO) { action() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "音源导入失败，请检查文件或 HTTPS 链接"
            } finally {
                working = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile { sources.importFile(uri) }
    }
    SettingsSection("自定义音源") {
        SettingsToggle("自动优选", auto, controls::setAutomatic, subtitle = "取得官方完整播放授权后，仅自动切换到实测音质更高的音源")
        items.forEachIndexed { index, source ->
            SettingsDivider()
            SettingsToggle(source.name, source.enabled, { sources.setEnabled(source.id, it) },
                subtitle = source.importedFrom, enabled = !working)
            pending[source.id]?.let { address ->
                SettingsLine("查看服务详情与风险说明", address, action = { grant = source to address })
            }
            source.origins.sorted().forEach { address ->
                SettingsLine("撤销授权", address, action = { sources.revoke(source.id, address) })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(enabled = index > 0, onClick = { sources.move(source.id, -1) }) { Text("上移") }
                TextButton(enabled = index < items.lastIndex, onClick = { sources.move(source.id, 1) }) { Text("下移") }
                TextButton(onClick = { removing = source }) { Text("移除") }
            }
        }
        SettingsDivider()
        SettingsLine("从文件导入", enabled = !working, accent = true, action = { picker.launch(arrayOf("*/*")) })
        SettingsDivider()
        SettingsLine("从链接导入", enabled = !working, accent = true, action = { link = "" })
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
    }
    link?.let { url ->
        AlertDialog(onDismissRequest = { link = null }, title = { Text("从 HTTPS 链接导入音源") },
            text = {
                Column {
                    OutlinedTextField(url, { if (it.length <= 2048) link = it }, label = { Text("脚本下载地址") }, singleLine = true)
                    Text("导入时会连接填写的地址下载脚本。脚本发起歌曲查询前须单独授权。")
                }
            },
            confirmButton = {
                TextButton(enabled = url.startsWith("https://"), onClick = {
                    link = null
                    importFile { sources.importUrl(url) }
                }) { Text("下载并导入") }
            },
            dismissButton = { TextButton(onClick = { link = null }) { Text("取消") } })
    }
    removing?.let { source ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("移除「${source.name}」？") },
            confirmButton = { TextButton(onClick = { sources.remove(source.id); removing = null }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
    grant?.let { (source, address) ->
        AlertDialog(onDismissRequest = { grant = null }, title = { Text("查看服务详情与风险说明") },
            text = { Text("${source.name} 请求访问 $address，用于查询音源。服务可接收歌曲标识、歌曲元数据和网络地址。Coda 不向音源脚本提供音乐账号凭证。") },
            confirmButton = { TextButton(onClick = { sources.grant(source.id, address); grant = null }) { Text("允许") } },
            dismissButton = { TextButton(onClick = { grant = null }) { Text("拒绝") } })
    }
}

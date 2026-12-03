package org.feoearth.coda

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val syncDescription = "选择各设备都能访问的同一个文件夹，以同步部分设置和接续播放。"

@Composable
internal fun HandoffSettingsSection(model: CodaModel, selectFolder: () -> Unit, openHandoff: () -> Unit) {
    SettingsSection("同步", footer = syncDescription) {
        SettingsToggle("同步", model.handoffConnected, change = { enabled ->
            if (enabled) selectFolder() else model.disconnectHandoff()
        }, enabled = !model.handoffWorking)
        SettingsDivider()
        SettingsLine("跨设备接续", kind = SettingsRowKind.Page, action = openHandoff)
        HandoffStatus(model)
    }
}

@Composable
internal fun HandoffSettingsContent(model: CodaModel, selectFolder: () -> Unit) {
    LaunchedEffect(model.handoffConnected, model.account?.id) { model.refreshHandoff() }
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsSection("同步文件夹", footer = syncDescription) {
            SettingsLine("选择同步文件夹", if (model.handoffConnected) "已连接" else "未连接", icon = PlayerIcons.Folder,
                enabled = !model.handoffWorking, accent = true, action = selectFolder)
            if (model.handoffConnected) {
                SettingsDivider(withIcon = true)
                SettingsLine("同步播放和歌词设置", icon = PlayerIcons.Cloud, enabled = !model.handoffWorking,
                    action = model::syncHandoffSettings)
                SettingsDivider(withIcon = true)
                SettingsLine("断开连接", icon = SettingsIcons.Link, enabled = !model.handoffWorking, accent = true,
                    action = model::disconnectHandoff)
            }
            HandoffStatus(model)
        }
        if (model.handoffConnected) {
            val ready = !model.handoffWorking && model.account != null
            SettingsSection("播放接续", footer = if (model.account == null) "使用同一网易云音乐账号才能接续播放。" else null) {
                SettingsLine("共享进度", icon = PlayerIcons.Cloud, enabled = ready && model.current != null && !model.playingPreview,
                    accent = true, action = model::publishHandoff)
                SettingsDivider(withIcon = true)
                SettingsLine("刷新设备", icon = SettingsIcons.Refresh, enabled = ready, action = model::refreshHandoff)
            }
            if (model.account != null && model.handoffOffers.isNotEmpty()) {
                SettingsSection("可接续的设备") {
                    model.handoffOffers.forEachIndexed { index, offer ->
                        if (index > 0) SettingsDivider()
                        SettingsLine(offer.track.title, subtitle = "${offer.device} · ${timeText(offer.position)}",
                            enabled = ready, kind = SettingsRowKind.Page, action = { model.continueHandoff(offer) })
                    }
                }
            }
        }
    }
}

@Composable
private fun HandoffStatus(model: CodaModel) {
    if (model.handoffWorking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
    model.handoffStatus?.let {
        Text(it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp, top = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

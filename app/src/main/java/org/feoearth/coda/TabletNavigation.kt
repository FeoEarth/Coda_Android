package org.feoearth.coda

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun TabletNavigation(
    model: CodaModel, selected: PhoneTab, settingsSelected: Boolean,
    onTab: (PhoneTab) -> Unit, onProvider: (MusicProvider) -> Unit,
    onAccount: () -> Unit, onSettings: () -> Unit, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = RoundedCornerShape(26.dp), color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TabletAccountMenu(model, onProvider, onAccount, Modifier.weight(1f))
                IconButton(onClick = onSettings, modifier = Modifier.size(44.dp).semantics { this.selected = settingsSelected }) {
                    Icon(Icons.Outlined.Settings, "设置", Modifier.size(20.dp),
                        tint = if (settingsSelected) colors.primary else colors.onSurfaceVariant)
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .selectableGroup().padding(top = 12.dp, bottom = 16.dp)) {
                Text("音乐", Modifier.padding(start = 12.dp, bottom = 6.dp).semantics { heading() },
                    fontSize = 20.sp, fontWeight = FontWeight.Bold)
                PhoneTab.entries.forEach { tab ->
                    val active = !settingsSelected && selected == tab
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(colors.onSurface.copy(alpha = if (active) .10f else 0f))
                        .selectable(selected = active, role = Role.Tab, onClick = { onTab(tab) })
                        .heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(tab.icon, null, Modifier.size(22.dp), tint = colors.primary)
                        Text(if (tab == PhoneTab.Library) "账户" else tab.title, fontSize = 16.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun TabletAccountMenu(model: CodaModel, onProvider: (MusicProvider) -> Unit, onAccount: () -> Unit, modifier: Modifier) {
    val provider = model.selectedProvider
    val nickname = model.profileNickname(provider)
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(modifier) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button,
            onClickLabel = "切换账号与平台") { expanded = true }.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (nickname == null) {
                Box(Modifier.size(40.dp).border(1.dp, colors.onSurfaceVariant.copy(alpha = .34f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Person, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                }
            } else {
                Artwork(Track("sidebar-account:" + provider.name, nickname, "", artwork = model.profileAvatar(provider)),
                    Modifier.size(40.dp), pixels = 96, circular = true) {
                    Text(nickname.take(1), fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(nickname ?: "游客", fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(provider.label, fontSize = 12.sp, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
        CodaMenu(expanded, { expanded = false }, "切换账号与平台", alignment = Alignment.Start) {
            MusicProvider.entries.forEach { source ->
                CodaMenuItem(source.label, selected = source == provider, subtitle = model.profileNickname(source)) {
                    expanded = false
                    if (source != provider) onProvider(source)
                }
            }
            CodaMenuDivider()
            CodaMenuItem(if (nickname == null) "登录账号" else "管理账号", icon = Icons.Default.AccountCircle) {
                expanded = false
                onAccount()
            }
        }
    }
}

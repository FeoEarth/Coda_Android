package org.feoearth.coda

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

@Composable
internal fun MusicAccountCards(
    model: CodaModel, reorder: Boolean = false,
    login: (MusicProvider) -> Unit, remove: (SavedMusicAccount) -> Unit,
) {
    val accounts = model.musicAccounts
    val animate = LocalGlassMetricsVisible.current && (accounts.enabledAccounts.isNotEmpty() ||
        accounts.directory.order.any(accounts.directory::guestEnabled))
    val clock = rememberAccountCardFlow(animate)
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (provider in accounts.directory.order) {
            val records = accounts.saved.filter { it.provider == provider }
            val entries: List<SavedMusicAccount?> = records.ifEmpty { listOf(null) }
            for (account in entries) key(provider, account?.id) {
                val enabled = account?.let(accounts.directory::enabled) ?: accounts.directory.guestEnabled(provider)
                val status = account?.let { accounts.statuses[provider to it.id] }
                var menu by remember { mutableStateOf(false) }
                val toggle = {
                    if (account == null) accounts.guest(provider)
                    else model.switchMusicAccount(provider, account.id, toggle = true)
                }
                Box {
                    val shape = ContinuousArtworkShape(16.dp)
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(shape)
                        .accountCardBackground(provider, enabled, clock)
                        .border(0.5.dp, Color.White.copy(alpha = .12f), shape)
                        .combinedClickable(enabled = !accounts.busy, role = Role.Switch,
                            onClick = { if (!reorder) toggle() }, onLongClick = { menu = true })
                        .semantics { stateDescription = if (enabled) "已启用" else "已关闭" }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (account == null) {
                            Box(Modifier.size(40.dp).background(Color.White.copy(alpha = .23f), CircleShape),
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Person, null, Modifier.size(24.dp), Color.White)
                            }
                        } else Artwork(Track("provider-account:${provider.name}:${account.id}", account.nickname, "", artwork = account.avatar),
                            Modifier.size(40.dp), circular = true, pixels = 96) {
                            Text(account.nickname.take(1), fontSize = 17.sp, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(PlatformMarks[provider], null, Modifier.size(16.dp), tint = Color.White)
                                Text(provider.label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (account != null) {
                                    val dot = when (status?.validity) {
                                        AccountValidity.Valid -> Color(0xFF34C759)
                                        AccountValidity.Expired -> Color(0xFFFF453A)
                                        else -> Color(0xFFAEAEB2)
                                    }
                                    Box(Modifier.size(10.dp).background(Color.White, CircleShape).padding(2.dp).background(dot, CircleShape))
                                }
                                val detail = if (account == null) "游客模式" else listOfNotNull(account.nickname,
                                    status?.membership, status?.validity?.takeIf { it == AccountValidity.Expired }?.title).joinToString(" · ")
                                Text(detail, color = Color.White.copy(alpha = .95f), fontSize = 12.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (reorder) {
                            Icon(Icons.Default.Menu, "拖动调整${provider.label}优先级",
                                Modifier.size(32.dp).pointerInput(provider) {
                                    var distance = 0f
                                    val step = 70.dp.toPx()
                                    detectVerticalDragGestures(onDragStart = { distance = 0f }) { change, delta ->
                                        change.consume()
                                        distance += delta
                                        if (abs(distance) >= step) {
                                            val offset = if (distance > 0) 1 else -1
                                            accounts.move(provider, offset)
                                            distance -= offset * step
                                        }
                                    }
                                }.padding(5.dp), tint = Color.White)
                        } else {
                            Box(Modifier.size(22.dp)
                                .background(if (enabled) Color.White else Color.Black.copy(alpha = .2f), CircleShape),
                                contentAlignment = Alignment.Center) {
                                Icon(if (enabled) Icons.Default.Check else CodaNavigationIcons.Minus, null,
                                    Modifier.size(12.dp), if (enabled) CodaRed else Color.White)
                            }
                        }
                    }
                    CodaMenu(menu, { menu = false }, provider.label) {
                        if (!reorder) CodaMenuItem(if (enabled) "关闭" else "启用") { menu = false; toggle() }
                        if (!reorder && account == null) CodaMenuItem("登录${provider.label}") { menu = false; login(provider) }
                        val index = accounts.directory.order.indexOf(provider)
                        if (index > 0) CodaMenuItem("上移平台") { menu = false; accounts.move(provider, -1) }
                        if (index < accounts.directory.order.lastIndex) CodaMenuItem("下移平台") { menu = false; accounts.move(provider, 1) }
                        if (!reorder && account != null) CodaMenuItem("移除账号") { menu = false; remove(account) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MusicAccountSwitcher(model: CodaModel, onFilter: (MusicProvider?) -> Unit, onSettings: () -> Unit,
    dismiss: () -> Unit) {
    val accounts = model.musicAccounts
    var adding by remember { mutableStateOf<MusicProvider?>(null) }
    var removing by remember { mutableStateOf<SavedMusicAccount?>(null) }
    val selected = accounts.directory.pageFilter
    androidx.compose.material3.AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("账号与平台") },
        text = {
            Column(Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box {
                    var choosing by remember { mutableStateOf(false) }
                    androidx.compose.material3.TextButton(onClick = { choosing = true }) {
                        Text("页面筛选 · ${selected?.label ?: "自动"}")
                    }
                    CodaMenu(choosing, { choosing = false }, "页面筛选") {
                        CodaMenuItem("自动", selected = selected == null) {
                            choosing = false
                            onFilter(null)
                        }
                        accounts.directory.order.forEach { provider ->
                            CodaMenuItem(provider.label, selected = selected == provider) {
                                choosing = false
                                onFilter(provider)
                            }
                        }
                    }
                }
                MusicAccountCards(model, login = { adding = it }, remove = { removing = it })
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = dismiss) { Text("完成") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onSettings) { Text("账号设置") } },
    )
    adding?.let { provider -> AccountSignInDialog(model, provider, addOnly = true) { adding = null } }
    removing?.let { item ->
        androidx.compose.material3.AlertDialog(onDismissRequest = { removing = null },
            title = { Text("移除${item.nickname}？") },
            text = { Text("将清除这台设备上保存的${item.provider.label}登录数据。") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { model.removeSavedMusicAccount(item); removing = null }) { Text("移除") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { removing = null }) { Text("取消") } })
    }
}

package org.feoearth.coda

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SidebarRowInset = 16.dp
private val SidebarRowPadding = 12.dp
private val SidebarRowShape = RoundedCornerShape(10.dp)

@Composable
internal fun TabletNavigation(
    model: CodaModel, route: PhoneDestination, settingsSelected: Boolean,
    onDestination: (PhoneDestination, String) -> Unit, onProvider: (MusicProvider) -> Unit,
    onAccount: () -> Unit, onSettings: () -> Unit, onDeleted: (CatalogEntry) -> Unit, modifier: Modifier,
) {
    val provider = model.selectedProvider
    val nickname = model.profileNickname(provider)
    val playlists = model.profilePlaylists()
    val signedIn = nickname != null
    val accountId = if (provider == MusicProvider.Netease) model.account?.id else null
    val library = remember(provider, signedIn, playlists) { tabletSidebarLibrary(provider, signedIn, playlists) }
    val selected = if (settingsSelected) null else route.sidebarRoot?.key ?: sidebarTabKey(route.tab)
    var creating by rememberSaveable(provider, nickname, accountId) { mutableStateOf(false) }
    var deleting by rememberSaveable(provider, nickname, accountId) { mutableStateOf<CatalogEntry?>(null) }
    if (creating && library.canCreate) CreateCloudPlaylistDialog(model) { creating = false }
    deleting?.takeIf(model::canEditPlaylist)?.let { entry ->
        DeleteCloudPlaylistDialog(model, entry, onDeleted) { deleting = null }
    }

    FloatingGlassSurface(modifier, shape = ContinuousGlassShape(26.dp), role = GlassRole.Sidebar) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 28.dp, end = SidebarRowInset, top = 8.dp).heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TabletAccountMenu(model, onProvider, onAccount, Modifier.weight(1f))
                SidebarSettingsButton(settingsSelected, onSettings)
            }
            key(provider, nickname, accountId) {
                val scroll = rememberLazyListState()
                Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().selectableGroup()) {
                    SidebarSelection(scroll, selected, Modifier.matchParentSize())
                    LazyColumn(state = scroll,
                        contentPadding = PaddingValues(start = SidebarRowInset, end = SidebarRowInset, top = 4.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        sidebarHeader("music", "音乐", first = true)
                        PhoneTab.entries.forEach { tab ->
                            val key = sidebarTabKey(tab)
                            item(key = key) {
                                SidebarRow(if (tab == PhoneTab.Library) "账户" else tab.title, selected == key, {
                                    onDestination(PhoneDestination(tab), key)
                                }, icon = { SidebarIcon(tab.icon) })
                            }
                        }
                        if (library.shortcuts.isNotEmpty()) {
                            sidebarHeader("library", "我的")
                            library.shortcuts.forEach { page ->
                                val key = sidebarPageKey(page)
                                item(key = key) {
                                    val title = if (page == PhonePage.Downloads) "已下载" else page.title
                                    SidebarRow(title, selected == key, {
                                        val entry = library.liked.takeIf { page == PhonePage.LikedSongs }
                                        val destination = if (entry != null) PhoneDestination(PhoneTab.Library, collection = entry)
                                            else PhoneDestination(PhoneTab.Library, page = page)
                                        onDestination(destination, key)
                                    }, icon = { SidebarLibraryIcon(page) })
                                }
                            }
                        }
                        if (library.owned.isNotEmpty() || library.canCreate) {
                            sidebarHeader("created", PhonePage.CreatedPlaylists.titleFor(provider)) {
                                if (library.canCreate) {
                                    IconButton(onClick = { creating = true }, enabled = !model.cloudLibraryUpdating,
                                        modifier = Modifier.size(44.dp)) {
                                        Icon(Icons.Default.Add, "新建歌单", Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            sidebarPlaylists(library.owned, model, selected, onDestination, onDelete = { deleting = it })
                        }
                        if (library.saved.isNotEmpty()) {
                            sidebarHeader("saved", PhonePage.SavedPlaylists.title)
                            sidebarPlaylists(library.saved, model, selected, onDestination, onDelete = { deleting = it })
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.sidebarHeader(
    key: String, title: String, first: Boolean = false, trailing: @Composable () -> Unit = {},
) {
    item(key = "sidebar-header:$key") {
        Row(Modifier.fillMaxWidth().padding(start = SidebarRowPadding, end = SidebarRowPadding,
            top = if (first) 0.dp else 22.dp, bottom = 6.dp).heightIn(min = 28.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() },
                fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
            trailing()
        }
    }
}

private fun LazyListScope.sidebarPlaylists(
    entries: List<CatalogEntry>, model: CodaModel, selected: String?,
    onDestination: (PhoneDestination, String) -> Unit, onDelete: (CatalogEntry) -> Unit,
) {
    items(entries, key = ::sidebarPlaylistKey) { entry ->
        val key = sidebarPlaylistKey(entry)
        var menu by remember { mutableStateOf(false) }
        val canDelete = model.canEditPlaylist(entry)
        val canUnsubscribe = model.cloudPlaylistsReady && model.canSubscribePlaylist(entry) && model.isPlaylistSubscribed(entry)
        Box(Modifier.animateItem()) {
            SidebarRow(entry.title, selected == key, {
                onDestination(PhoneDestination(PhoneTab.Library, collection = entry), key)
            }, onLongClick = { menu = true }, icon = {
                Artwork(entry.displayTrack(), Modifier.size(24.dp), 6.dp, 64)
            })
            CodaMenu(menu, { menu = false }, "歌单操作", width = 208.dp) {
                CodaMenuItem("播放", icon = PlayerIcons.Play) {
                    menu = false
                    model.playSidebarPlaylist(entry)
                }
                if (canDelete || canUnsubscribe) CodaMenuDivider()
                if (canDelete) {
                    CodaMenuItem("删除歌单", icon = Icons.Default.Delete, destructive = true,
                        enabled = !model.cloudLibraryUpdating) {
                        menu = false
                        onDelete(entry)
                    }
                } else if (canUnsubscribe) {
                    CodaMenuItem("取消收藏", icon = PlayerIcons.Star, enabled = !model.cloudLibraryUpdating) {
                        menu = false
                        if (model.isPlaylistSubscribed(entry)) model.togglePlaylistSubscription(entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarRow(
    title: String, active: Boolean, open: () -> Unit, onLongClick: (() -> Unit)? = null, icon: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val overlay = when {
        pressed -> .08f
        hovered && !active -> .05f
        else -> 0f
    }
    val scale by animateFloatAsState(if (pressed && ValueAnimator.areAnimatorsEnabled()) .97f else 1f,
        spring(dampingRatio = .80f), label = "Sidebar row press")
    Row(Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }.clip(SidebarRowShape)
        .background(colors.onSurface.copy(alpha = overlay))
        .semantics { selected = active }
        .combinedClickable(interactionSource = interactions, indication = null, role = Role.Button,
            onClick = open, onLongClick = onLongClick, onLongClickLabel = if (onLongClick != null) "歌单操作" else null)
        .heightIn(min = 44.dp).padding(horizontal = SidebarRowPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(SidebarRowPadding), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { icon() }
        Text(title, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SidebarSelection(list: LazyListState, selection: String?, modifier: Modifier) {
    val translation = remember { Animatable(0f) }
    var previous by remember { mutableStateOf(selection) }
    LaunchedEffect(selection) {
        val items = list.layoutInfo.visibleItemsInfo
        val old = previous?.let { key -> items.firstOrNull { it.key == key } }
        val next = selection?.let { key -> items.firstOrNull { it.key == key } }
        previous = selection
        val offset = if (old != null && next != null && ValueAnimator.areAnimatorsEnabled()) {
            old.offset - next.offset + translation.value
        } else 0f
        translation.snapTo(offset)
        if (offset != 0f) translation.animateTo(0f, spring(dampingRatio = .86f, stiffness = 420f))
    }
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f)
    Canvas(modifier) {
        val item = selection?.let { key -> list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } }
            ?: return@Canvas
        val inset = SidebarRowInset.toPx()
        drawRoundRect(color, topLeft = Offset(inset, item.offset - list.layoutInfo.viewportStartOffset + translation.value),
            size = Size((size.width - inset * 2).coerceAtLeast(0f), item.size.toFloat()), cornerRadius = CornerRadius(10.dp.toPx()))
    }
}

@Composable
private fun SidebarIcon(icon: ImageVector) {
    Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SidebarLibraryIcon(page: PhonePage) {
    val icon = when (page) {
        PhonePage.LikedSongs -> Icons.Default.Favorite
        PhonePage.Downloads -> PlayerIcons.Downloads
        PhonePage.OnlineHistory -> PlayerIcons.Clock
        PhonePage.Collections -> PlayerIcons.Star
        PhonePage.Cloud -> PlayerIcons.Cloud
        else -> PlayerIcons.Folder
    }
    SidebarIcon(icon)
}

@Composable
private fun SidebarSettingsButton(active: Boolean, open: () -> Unit) {
    var turns by rememberSaveable { mutableIntStateOf(0) }
    val rotation by animateFloatAsState(turns * 180f, spring(dampingRatio = .80f), label = "Sidebar settings icon")
    IconButton(onClick = {
        if (ValueAnimator.areAnimatorsEnabled()) turns++
        open()
    }, modifier = Modifier.size(44.dp, 56.dp).semantics { selected = active }) {
        Icon(Icons.Outlined.Settings, "设置", Modifier.size(17.dp).graphicsLayer { rotationZ = rotation },
            tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun TabletAccountMenu(model: CodaModel, onProvider: (MusicProvider) -> Unit, onAccount: () -> Unit, modifier: Modifier) {
    val provider = model.selectedProvider
    val nickname = model.profileNickname(provider)
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val chevron by animateFloatAsState(if (expanded) 90f else 0f, spring(dampingRatio = .85f), label = "Sidebar account disclosure")
    val providers = MusicProvider.entries.sortedBy { model.profileNickname(it) == null }
    Box(modifier) {
        SidebarIdentity(model, provider, nickname, Modifier.fillMaxWidth().clip(SidebarRowShape)
            .clickable(role = Role.Button, onClickLabel = "切换账号与平台") { expanded = true }
            .padding(vertical = 6.dp), chevron)
        CodaMenu(expanded, { expanded = false }, "切换账号与平台", alignment = Alignment.Start, width = 300.dp) {
            providers.forEach { source ->
                val current = source == provider
                Row(Modifier.fillMaxWidth().clip(SidebarRowShape)
                    .background(colors.onSurface.copy(alpha = if (current) .06f else 0f))
                    .selectable(selected = current, enabled = expanded, role = Role.RadioButton, onClick = {
                        expanded = false
                        if (!current) onProvider(source)
                    }).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SidebarIdentity(model, source, model.profileNickname(source), Modifier.weight(1f))
                    if (current) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = colors.primary)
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

@Composable
private fun SidebarIdentity(model: CodaModel, provider: MusicProvider, nickname: String?, modifier: Modifier, chevron: Float? = null) {
    val colors = MaterialTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (nickname == null) {
            val outline = colors.onSurfaceVariant.copy(alpha = .35f)
            Box(Modifier.size(40.dp).clip(CircleShape).drawBehind {
                val stroke = 1.5.dp.toPx()
                drawCircle(outline, radius = (size.minDimension - stroke) / 2f,
                    style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
            }, contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Person, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant.copy(alpha = .64f))
            }
        } else {
            Artwork(Track("sidebar-account:${provider.name}", nickname, "", artwork = model.profileAvatar(provider)),
                Modifier.size(40.dp), pixels = 96, circular = true) {
                Text(nickname.take(1), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(provider.label, Modifier.weight(1f, fill = false), fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (chevron != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                    Modifier.size(14.dp).graphicsLayer { rotationZ = chevron }, tint = colors.primary)
            }
            Text(nickname ?: "游客", fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

package org.feoearth.coda

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat

@Composable
internal fun LibraryProfile(
    model: CodaModel, bottom: Dp, onPage: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit,
    onAccount: () -> Unit, onSettings: () -> Unit, onSignOut: () -> Unit, wide: Boolean = false,
) {
    val provider = model.selectedProvider
    val netease = provider == MusicProvider.Netease
    val canManageCollections = netease || provider == MusicProvider.QQ
    val tabVisible = LocalPhoneTabVisible.current
    val nickname = model.profileNickname(provider)
    val playlists = model.profilePlaylists()
    val classified = provider.separatesSavedPlaylists
    val stats = model.listeningStatistics
    val number = NumberFormat.getIntegerInstance()
    fun count(value: Int?): String = value?.let(number::format) ?: "—"
    val login = "登录${provider.label}"
    val subtitle = when {
        nickname == null -> login
        netease -> "Lv.${stats?.level ?: "—"} · 累计听歌 ${count(stats?.songs)} 首"
        else -> provider.label
    }
    val metadata = when {
        nickname == null -> "同步我喜欢的音乐、歌单与收藏"
        netease -> "${count(stats?.follows)} 关注 · ${count(stats?.followers)} 粉丝 · ${count(stats?.playlists)} 歌单"
        else -> "${number.format(playlists.size)} 个歌单"
    }
    LaunchedEffect(tabVisible, provider, model.subscriptionSessionVersion) {
        if (tabVisible && canManageCollections) {
            if (netease) model.loadListeningStatistics()
            model.loadSubscriptions(CatalogKind.Albums)
            model.loadSubscriptions(CatalogKind.Artists)
        }
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    if (tabVisible && creating && canManageCollections && nickname != null) CreateCloudPlaylistDialog(model) { creating = false }
    val scroll = rememberLazyListState()
    val compactTitle by remember { derivedStateOf { scroll.firstVisibleItemIndex > 0 } }
    Column(Modifier.fillMaxSize()) {
        if (!wide) Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
            Crossfade(compactTitle, animationSpec = tween(160), label = "Library navigation title") { visible ->
                if (visible) Text("我的", Modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
            IconButton(onClick = onSettings, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) {
                Icon(Icons.Outlined.Settings, "设置", tint = MaterialTheme.colorScheme.onBackground)
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val width = maxWidth
            LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = bottom + 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (!wide) item(key = "profile title") {
                    Box(Modifier.padding(horizontal = catalogInset(false))) { PageTitle("我的", root = false) }
                }
                item(key = "profile header") {
                    val cover = Track("profile:${provider.name}", nickname ?: "我的", subtitle,
                        artwork = model.profileAvatar(provider))
                    CoverDetailHero(cover, metadata, width, wide, circularArtwork = true, showsAvatar = false) {
                        Column(horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (nickname == null) TextButton(onClick = onAccount) { Text(login, fontSize = 17.sp) }
                            ProfileActions(model, nickname != null, playlists.firstOrNull(CatalogEntry::likedList),
                                onPage, onCollection, onAccount, onSignOut)
                        }
                    }
                }
                if (nickname != null) {
                    item(key = PhonePage.CreatedPlaylists.name) {
                        val created = playlists.forSection(PhonePage.CreatedPlaylists, classified)
                        ProfileShelf(
                            PhonePage.CreatedPlaylists.titleFor(provider), created, onCollection,
                            open = { onPage(PhonePage.CreatedPlaylists) },
                            empty = model.profilePlaylistStatus() ?: "暂无歌单",
                            addPlaylist = { creating = true },
                            canAddPlaylist = canManageCollections && !model.cloudLibraryUpdating,
                        )
                    }
                    if (classified) item(key = PhonePage.SavedPlaylists.name) {
                        ProfileShelf(PhonePage.SavedPlaylists.title,
                            playlists.forSection(PhonePage.SavedPlaylists, classified), onCollection,
                            { onPage(PhonePage.SavedPlaylists) }, "暂无收藏歌单")
                    }
                    if (canManageCollections) {
                        item(key = PhonePage.SavedAlbums.name) {
                            val saved = model.subscriptionContent(CatalogKind.Albums)
                            ProfileShelf(PhonePage.SavedAlbums.title, saved.entries, onCollection,
                                { onPage(PhonePage.SavedAlbums) }, saved.error ?: "还没有收藏专辑", loading = saved.loading)
                        }
                        item(key = PhonePage.FollowedArtists.name) {
                            val saved = model.subscriptionContent(CatalogKind.Artists)
                            ProfileShelf(PhonePage.FollowedArtists.title, saved.entries, onCollection,
                                { onPage(PhonePage.FollowedArtists) }, saved.error ?: "还没有收藏歌手", loading = saved.loading)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileActions(
    model: CodaModel, signedIn: Boolean, liked: CatalogEntry?,
    onPage: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit, onAccount: () -> Unit, onSignOut: () -> Unit,
) {
    val provider = model.selectedProvider
    val netease = provider == MusicProvider.Netease
    val hasRecent = provider.hasOnlineHistory
    var menu by remember { mutableStateOf(false) }
    fun open(page: PhonePage, requiresLogin: Boolean = true) {
        menu = false
        if (requiresLogin && !signedIn) onAccount() else onPage(page)
    }
    DetailActionRow {
        if (netease || provider == MusicProvider.QQ) DetailIconButton(PlayerIcons.Cloud, "云盘") { open(PhonePage.Cloud) }
        DetailPrimaryButton(
            if (hasRecent) "最近" else PhonePage.Favorites.title,
            if (hasRecent) PlayerIcons.Clock else Icons.Default.Favorite,
            Modifier.weight(1f), enabled = hasRecent || !signedIn || liked != null,
        ) {
            when {
                hasRecent -> open(PhonePage.OnlineHistory)
                liked != null -> onCollection(liked)
                else -> onAccount()
            }
        }
        Box {
            DetailIconButton(PlayerIcons.More, "更多操作") { menu = true }
            CodaMenu(menu, { menu = false }, "更多操作", anchorVisible = LocalPhoneTabVisible.current, width = 220.dp) {
                if (netease || provider == MusicProvider.QQ) {
                    CodaMenuItem(PhonePage.ListeningRank.title, icon = PlayerIcons.PlayRanking) { open(PhonePage.ListeningRank) }
                }
                CodaMenuItem(PhonePage.Downloads.title, icon = PlayerIcons.Downloads) { open(PhonePage.Downloads, requiresLogin = false) }
                CodaMenuDivider()
                CodaMenuItem("本地收藏", icon = Icons.Default.FavoriteBorder) { open(PhonePage.Favorites, requiresLogin = false) }
                CodaMenuItem(PhonePage.History.title, icon = PlayerIcons.Clock) { open(PhonePage.History, requiresLogin = false) }
                CodaMenuItem(PhonePage.Files.title, icon = PlayerIcons.Folder) { open(PhonePage.Files, requiresLogin = false) }
                if (signedIn) {
                    CodaMenuDivider()
                    CodaMenuItem("退出登录", icon = Icons.AutoMirrored.Filled.ExitToApp, destructive = true) {
                        menu = false
                        if (netease) model.signOut() else model.signOutProvider(provider)
                        onSignOut()
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileShelf(
    title: String, entries: List<CatalogEntry>, onCollection: (CatalogEntry) -> Unit, open: () -> Unit,
    empty: String, loading: Boolean = false, addPlaylist: (() -> Unit)? = null, canAddPlaylist: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            CatalogSectionHeader(title, Modifier.weight(1f, fill = false), open)
            if (addPlaylist != null) {
                Spacer(Modifier.weight(1f))
                IconButton(onClick = addPlaylist, enabled = canAddPlaylist, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Add, "新建歌单", Modifier.size(18.dp))
                }
            }
        }
        if (entries.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = catalogInset(false)),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(entries, key = { it.remoteKey ?: it.id.toString() }) { entry ->
                    val itemWidth = if (entry.kind == CatalogKind.Artists) 80.dp else CatalogCoverSize
                    CatalogCoverCard(entry, Modifier.width(itemWidth), onCollection, profileCoverSubtitle(entry),
                        reserveTitleSpace = entry.kind == CatalogKind.Playlists)
                }
            }
        } else if (loading) {
            FeedStatus(true, false, "") {}
        } else {
            Box(Modifier.padding(horizontal = 16.dp)) { MutedText(empty) }
        }
    }
}

@Composable
internal fun LibrarySectionPage(
    model: CodaModel, page: PhonePage, kind: CatalogKind?, bottom: Dp, wide: Boolean,
    back: () -> Unit, onCollection: (CatalogEntry) -> Unit,
) {
    val provider = model.selectedProvider
    val subscriptions = kind?.let(model::subscriptionContent)
    val entries = subscriptions?.entries ?: model.profilePlaylists().forSection(page, provider.separatesSavedPlaylists)
    Column(Modifier.fillMaxSize()) {
        CatalogBackBar("我的", page.titleFor(provider), back)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = maxWidth
            LazyColumn(contentPadding = PaddingValues(top = 16.dp, bottom = bottom + 16.dp)) {
                if (entries.isEmpty() || subscriptions?.error != null) item {
                    Box(Modifier.fillMaxWidth().heightIn(min = if (entries.isEmpty()) 300.dp else 0.dp),
                        contentAlignment = Alignment.Center) {
                        FeedStatus(
                            subscriptions?.loading == true, subscriptions?.error != null,
                            if (kind == null) model.profilePlaylistStatus() ?: "暂无内容" else "暂无内容",
                        ) {
                            if (kind != null) model.loadSubscriptions(kind, refresh = true)
                        }
                    }
                }
                catalogGrid(entries, width, catalogInset(wide), onCollection, artistSize = if (wide) 100.dp else 80.dp,
                    reserveTitleSpace = kind == null, subtitle = ::profileCoverSubtitle)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryCollections(
    model: CodaModel, bottom: Dp, wide: Boolean, showBack: Boolean, back: () -> Unit,
    open: (CatalogEntry) -> Unit, onAccount: () -> Unit,
) {
    val visible = LocalPhoneTabVisible.current
    val signedIn = model.selectedProvider == MusicProvider.Netease && model.account != null
    val kinds = listOf(CatalogKind.Albums, CatalogKind.Artists)
    var kind by rememberSaveable { mutableStateOf(CatalogKind.Albums) }
    LaunchedEffect(visible, signedIn, model.subscriptionSessionVersion) {
        if (visible && signedIn) kinds.forEach { model.loadSubscriptions(it) }
    }
    val albums = model.subscriptionContent(CatalogKind.Albums)
    val artists = model.subscriptionContent(CatalogKind.Artists)
    val content = if (kind == CatalogKind.Albums) albums else artists
    Column(Modifier.fillMaxSize()) {
        if (showBack) CatalogBackBar("账户", PhonePage.Collections.title, back)
        if (!signedIn) {
            CenterMessage {
                Text("登录网易云音乐后查看我的收藏")
                TextButton(onClick = onAccount) { Text("登录") }
            }
        } else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val width = maxWidth
            LazyColumn(contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
                item(key = "collections header") {
                    val cover = Track("saved-collections", PhonePage.Collections.title, "我的音乐",
                        artwork = albums.entries.firstOrNull()?.artwork)
                    CoverDetailHero(cover, "${albums.entries.size} 张专辑 · ${artists.entries.size} 位歌手",
                        width, wide, circularArtwork = false, showsAvatar = false) {
                        SingleChoiceSegmentedButtonRow(Modifier.widthIn(max = 240.dp).fillMaxWidth()) {
                            kinds.forEachIndexed { index, choice ->
                                SegmentedButton(shape = SegmentedButtonDefaults.itemShape(index, kinds.size),
                                    onClick = { kind = choice }, selected = kind == choice) { Text(choice.label) }
                            }
                        }
                    }
                }
                if (content.loading || content.error != null || content.entries.isEmpty()) item(key = "collection status") {
                    Box(Modifier.fillMaxWidth().heightIn(min = if (content.entries.isEmpty()) 200.dp else 0.dp),
                        contentAlignment = Alignment.Center) {
                        FeedStatus(content.loading, content.error != null,
                            if (content.entries.isNotEmpty()) "" else if (kind == CatalogKind.Albums) "还没有收藏专辑" else "还没有关注歌手") {
                            model.loadSubscriptions(kind, refresh = true)
                        }
                    }
                }
                catalogGrid(content.entries, width, catalogInset(wide), open,
                    artistSize = if (wide) 100.dp else 80.dp, subtitle = ::profileCoverSubtitle)
            }
        }
    }
}

private fun profileCoverSubtitle(entry: CatalogEntry): String? = when (entry.kind) {
    CatalogKind.Playlists -> if (entry.trackCount > 0 || entry.provider == MusicProvider.Netease) "${entry.trackCount} 首" else null
    CatalogKind.Albums -> entry.subtitle
    else -> null
}

internal val MusicProvider.separatesSavedPlaylists: Boolean
    get() = this == MusicProvider.Netease || this == MusicProvider.QQ || this == MusicProvider.Bodian

private fun List<CatalogEntry>.forSection(page: PhonePage, separatesSaved: Boolean): List<CatalogEntry> {
    if (page == PhonePage.SavedPlaylists) return filterNot { it.owned || it.likedList }
    val liked = firstOrNull(CatalogEntry::likedList)
    return listOfNotNull(liked) + filter { it != liked && (!separatesSaved || it.owned) }
}

internal fun CodaModel.profileNickname(provider: MusicProvider): String? =
    if (provider == MusicProvider.Netease) account?.nickname else providerAccounts[provider]?.nickname

internal fun CodaModel.profileAvatar(provider: MusicProvider): String? =
    if (provider == MusicProvider.Netease) account?.avatar else providerAccounts[provider]?.avatar

internal fun CodaModel.profilePlaylists(): List<CatalogEntry> =
    if (selectedProvider == MusicProvider.Netease) cloudPlaylists else providerAccounts[selectedProvider]?.playlists.orEmpty()

private fun CodaModel.profilePlaylistStatus(): String? =
    if (selectedProvider == MusicProvider.Netease) accountStatus else providerAccounts[selectedProvider]?.status

@Composable
internal fun MusicAccountCards(
    model: CodaModel, select: (MusicProvider) -> Unit, manage: (MusicProvider) -> Unit,
    remove: (SavedMusicAccount) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val saved = model.savedMusicAccounts
    val storedProviders = saved.map(SavedMusicAccount::provider).toSet()
    val cards = saved.map { it.provider to it } + MusicProvider.entries.filter { provider ->
        provider !in storedProviders || (provider == model.selectedProvider && saved.none { it.provider == provider && it.active })
    }.map { it to null }
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(cards, key = { (provider, record) -> "${provider.name}:${record?.id.orEmpty()}" }) { (provider, item) ->
            val nickname = item?.nickname ?: model.profileNickname(provider).takeIf { provider !in storedProviders }
            val status = item?.let { model.savedAccountStatuses[provider to it.id] }
            val current = provider == model.selectedProvider && (item?.active != false)
            val shape = RoundedCornerShape(16.dp)
            val guestOutline = colors.onSurfaceVariant.copy(alpha = .26f)
            val outline = when {
                current -> Modifier.border(1.dp, CodaRed.copy(alpha = .6f), shape)
                nickname == null -> Modifier.drawBehind {
                    val stroke = 1.dp.toPx()
                    drawRoundRect(guestOutline, topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(size.width - stroke, size.height - stroke), cornerRadius = CornerRadius(16.dp.toPx()),
                        style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
                }
                else -> Modifier
            }
            Box(
                Modifier.width(132.dp).clip(shape)
                    .background(colors.onSurface.copy(alpha = when {
                        current -> .08f
                        nickname == null -> .025f
                        else -> .05f
                    }))
                    .then(outline).selectable(selected = current, role = Role.Button, onClick = {
                        if (item != null && !item.active) model.switchMusicAccount(provider, item.id)
                        else if (!current) select(provider)
                    }),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 16.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                    if (nickname == null) {
                        val border = colors.onSurfaceVariant.copy(alpha = .35f)
                        Box(Modifier.matchParentSize().drawBehind {
                            drawCircle(border, radius = (size.minDimension - 2.dp.toPx()) / 2,
                                style = Stroke(width = 1.5.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
                        }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Person, null, Modifier.size(30.dp), tint = colors.onSurfaceVariant.copy(alpha = .45f))
                        }
                    } else Artwork(
                        Track("account:${provider.name}", nickname, "", artwork = item?.avatar ?: model.profileAvatar(provider).takeIf { item == null }),
                        Modifier.fillMaxSize(), pixels = 144, circular = true,
                    ) {
                        Text(nickname.take(1), color = colors.onSurfaceVariant, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (current) {
                        Box(Modifier.matchParentSize().border(2.dp, CodaRed, CircleShape))
                        Box(Modifier.align(Alignment.BottomEnd).size(20.dp).background(CodaRed, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Check, "使用中", Modifier.size(14.dp), tint = Color.White)
                        }
                    }
                }
                Text(nickname ?: if (current) "游客" else "未登录", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    color = if (nickname == null) colors.onSurfaceVariant else colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(provider.label, color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
                if (item == null) Text(
                    if (nickname == null) "登录" else "管理",
                    Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = { manage(provider) })
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    color = colors.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                ) else Text(status?.membership ?: when (status?.validity) {
                    AccountValidity.Checking -> "查询中…"
                    AccountValidity.Expired -> "登录已失效"
                    else -> "会员状态未知"
                }, color = if (status?.membership in listOf(null, "非会员", "会员状态未知")) colors.onSurfaceVariant else CodaRed,
                    modifier = Modifier.padding(vertical = 3.dp), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (item != null) {
                    val validity = status?.validity ?: AccountValidity.Unknown
                    val dot = when (validity) {
                        AccountValidity.Valid -> Color(0xff34c759)
                        AccountValidity.Expired -> CodaRed
                        else -> colors.onSurfaceVariant.copy(alpha = .45f)
                    }
                    Box(Modifier.align(Alignment.TopStart).padding(12.dp).size(7.dp).background(dot, CircleShape)
                        .semantics { contentDescription = validity.title })
                    IconButton(onClick = { remove(item) }, modifier = Modifier.align(Alignment.TopEnd).size(36.dp)) {
                        Icon(SettingsIcons.Remove, "移除${item.nickname}", Modifier.size(17.dp), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

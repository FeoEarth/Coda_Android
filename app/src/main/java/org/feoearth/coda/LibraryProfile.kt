package org.feoearth.coda

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LibraryProfile(
    model: CodaModel, bottom: Dp, onPage: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit,
    onAccount: () -> Unit, onSettings: () -> Unit, onSignOut: () -> Unit, onProvider: (MusicProvider) -> Unit, wide: Boolean = false,
) {
    val provider = model.pageProvider
    val netease = provider == MusicProvider.Netease
    val canManageCollections = netease || provider == MusicProvider.QQ || provider == MusicProvider.Qishui
    val tabVisible = LocalPhoneTabVisible.current
    val nickname = model.profileNickname(provider).takeIf { model.musicAccounts.requestContext(provider).accountID != null }
    val playlists = model.profilePlaylists()
    val classified = provider.separatesSavedPlaylists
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
                if (visible) Text("音乐库", Modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
            IconButton(onClick = onSettings, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) {
                Icon(Icons.Outlined.Settings, "设置", tint = MaterialTheme.colorScheme.onBackground)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = bottom + 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (!wide) item(key = "profile title") {
                    Box(Modifier.padding(horizontal = catalogInset(false))) { PageTitle("音乐库", root = false) }
                }
                item(key = "profile header") {
                    val cloudProvider = model.musicAccounts.enabledAccounts.firstOrNull {
                        it.provider == provider && it.provider in listOf(MusicProvider.Netease, MusicProvider.QQ)
                    } ?: model.musicAccounts.enabledAccounts.firstOrNull {
                        it.provider in listOf(MusicProvider.Netease, MusicProvider.QQ)
                    }
                    LibraryAccountHeader(model, catalogInset(wide), onLogin = onAccount, onCloud = {
                        cloudProvider?.let { target ->
                            if (target.provider != provider) onProvider(target.provider)
                            onPage(PhonePage.Cloud)
                        }
                    }, onRecents = { onPage(PhonePage.History) }, onDownloads = { onPage(PhonePage.Downloads) }) { side ->
                        ProfileMore(model, nickname != null, onPage, onAccount, onSignOut, side)
                    }
                }
                if (nickname != null) {
                    if (provider == MusicProvider.Qishui) item("qishui library permission") {
                        QishuiAccountPermissionLink(model.musicAccounts.requestContext(provider).accountID)
                    }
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
private fun ProfileMore(
    model: CodaModel, signedIn: Boolean, onPage: (PhonePage) -> Unit, onAccount: () -> Unit,
    onSignOut: () -> Unit, side: Dp,
) {
    val provider = model.pageProvider
    val netease = provider == MusicProvider.Netease
    var menu by remember { mutableStateOf(false) }
    fun open(page: PhonePage, requiresLogin: Boolean = true) {
        menu = false
        if (requiresLogin && !signedIn) onAccount() else onPage(page)
    }
    Box {
        LibraryShortcut(PlayerIcons.More, "更多操作", side, interactive = true) { menu = true }
        CodaMenu(menu, { menu = false }, "更多操作", anchorVisible = LocalPhoneTabVisible.current, width = 220.dp) {
            if (netease || provider == MusicProvider.QQ) CodaMenuItem(PhonePage.ListeningRank.title, icon = PlayerIcons.PlayRanking) {
                open(PhonePage.ListeningRank)
            }
            if (provider.hasOnlineHistory) CodaMenuItem("平台最近播放", icon = PlayerIcons.Clock) { open(PhonePage.OnlineHistory) }
            CodaMenuItem("本地收藏", icon = Icons.Default.FavoriteBorder) { open(PhonePage.Favorites, requiresLogin = false) }
            CodaMenuItem(PhonePage.Files.title, icon = PlayerIcons.Folder) { open(PhonePage.Files, requiresLogin = false) }
            CodaMenuItem("账号管理") { menu = false; onAccount() }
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
    val provider = model.pageProvider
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
    val signedIn = model.pageProvider == MusicProvider.Netease && model.account != null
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
    get() = this == MusicProvider.Netease || this == MusicProvider.QQ || this == MusicProvider.Bodian || this == MusicProvider.Qishui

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
    if (musicAccounts.requestContext(pageProvider).accountID == null) emptyList()
    else if (pageProvider == MusicProvider.Netease) cloudPlaylists else providerAccounts[pageProvider]?.playlists.orEmpty()

private fun CodaModel.profilePlaylistStatus(): String? =
    if (pageProvider == MusicProvider.Netease) accountStatus else providerAccounts[pageProvider]?.status

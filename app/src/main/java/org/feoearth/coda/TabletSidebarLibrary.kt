package org.feoearth.coda

internal data class TabletSidebarLibrary(
    val shortcuts: List<PhonePage>,
    val liked: CatalogEntry?,
    val owned: List<CatalogEntry>,
    val saved: List<CatalogEntry>,
    val canCreate: Boolean,
)

internal fun tabletSidebarLibrary(
    provider: MusicProvider, signedIn: Boolean, playlists: List<CatalogEntry>,
): TabletSidebarLibrary {
    val entries = if (signedIn) {
        playlists.filter { it.provider == provider && it.kind == CatalogKind.Playlists }.distinctBy(::sidebarPlaylistKey)
    } else emptyList()
    val liked = entries.firstOrNull(CatalogEntry::likedList)
    val netease = provider == MusicProvider.Netease
    val hasCloud = netease || provider == MusicProvider.QQ
    val hasCollections = hasCloud || provider == MusicProvider.Qishui
    val separatesSaved = provider.separatesSavedPlaylists
    val shortcuts = buildList {
        if (signedIn && (netease || liked != null)) add(PhonePage.LikedSongs)
        if (netease || provider == MusicProvider.Kugou) add(PhonePage.Downloads)
        if (signedIn && provider.hasOnlineHistory) add(PhonePage.OnlineHistory)
        if (signedIn && hasCollections) {
            if (provider == MusicProvider.QQ) add(PhonePage.ListeningRank)
            add(PhonePage.Collections)
            if (hasCloud) add(PhonePage.Cloud)
        }
    }
    return TabletSidebarLibrary(
        shortcuts = shortcuts,
        liked = liked,
        owned = entries.filter { !it.likedList && (!separatesSaved || it.owned) },
        saved = if (separatesSaved) entries.filterNot { it.owned || it.likedList } else emptyList(),
        canCreate = signedIn && hasCollections,
    )
}

internal fun sidebarTabKey(tab: PhoneTab): String = "tab:${tab.name}"

internal fun sidebarPageKey(page: PhonePage): String = "library:${page.name}"

internal fun sidebarPlaylistKey(entry: CatalogEntry): String =
    "playlist:${entry.provider}:${entry.id}:${entry.remoteKey.orEmpty()}"

package org.feoearth.coda

import java.io.Serializable

internal enum class ArtistSection(val title: String) {
    Songs("热门单曲"), Albums("专辑"), Singles("EP 与单曲"),
}

internal data class ArtistSectionDestination(val artist: CatalogEntry, val section: ArtistSection) : Serializable

internal data class QQSongDestination(val mid: String, val id: Long?, val origin: PhoneDestination) : Serializable

internal data class TabletSidebarRoot(val key: String, val depth: Int) : Serializable {
    private companion object {
        const val serialVersionUID = 1L
    }
}

internal data class PhoneDestination(
    val tab: PhoneTab,
    val page: PhonePage? = null,
    val collection: CatalogEntry? = null,
    val ancestors: List<CatalogEntry>? = null,
    val exploreCategory: String? = null,
    val artistSection: ArtistSectionDestination? = null,
    val sidebarRoot: TabletSidebarRoot? = null,
    val qqSong: QQSongDestination? = null,
) : Serializable {
    val collections: List<CatalogEntry> get() = ancestors.orEmpty() + listOfNotNull(collection)
    val depth: Int get() = (if (page != null) 1 else 0) + collections.size + (if (artistSection != null) 1 else 0) +
        (qqSong?.let { it.origin.depth + 1 } ?: 0)
    val isSidebarRoot: Boolean get() = sidebarRoot?.depth == depth
    val visibleArtistSection: ArtistSection? get() = artistSection?.takeIf { collection?.matches(it.artist) == true }?.section
    val pageTitle: String? get() = exploreCategory ?: page?.titleFor(collection?.provider ?: MusicProvider.Netease)
        ?: "歌曲相关内容".takeIf { qqSong != null }
    val pageStateKey: String get() = qqSong?.let { "$tab/qq-song/${it.mid}/${it.origin.depth}" }
        ?: exploreCategory?.let { "$tab/$page/$it" } ?: "$tab/$page"
    val collectionStateKey: String? get() = collection?.let { entry ->
        visibleArtistSection?.let { sectionKey(entry, it) } ?: stateKey(entry)
    }
    val collectionStateKeys: List<String> get() = collections.map(::stateKey) +
        listOfNotNull(artistSection?.let { sectionKey(it.artist, it.section) }) + qqSong?.origin?.collectionStateKeys.orEmpty()

    private fun stateKey(entry: CatalogEntry) =
        "$pageStateKey/${entry.provider}/${entry.kind}/${entry.id}/${entry.remoteKey}"

    private fun sectionKey(artist: CatalogEntry, section: ArtistSection) = "${stateKey(artist)}/$section"

    fun openRelated(entry: CatalogEntry): PhoneDestination {
        val trail = collections
        val existing = trail.indexOfLast { it.matches(entry) }
        val prefix = if (existing >= 0) trail.take(existing) else trail
        val section = artistSection?.takeIf { section -> prefix.any { it.matches(section.artist) } }
        return copy(collection = entry, ancestors = prefix.takeIf { it.isNotEmpty() }, artistSection = section)
    }

    fun parent(): PhoneDestination {
        val trail = ancestors.orEmpty()
        val parent = when {
            visibleArtistSection != null -> copy(artistSection = null)
            collection != null -> copy(collection = trail.lastOrNull(), ancestors = trail.dropLast(1).takeIf { it.isNotEmpty() })
            qqSong != null -> qqSong.origin
            else -> copy(page = null, exploreCategory = null)
        }
        return if (sidebarRoot != null && parent.depth < sidebarRoot.depth) parent.copy(sidebarRoot = null) else parent
    }

    private companion object {
        const val serialVersionUID = 3032187349112933654L
    }
}

internal data class PhoneNavigation(
    val tab: PhoneTab = PhoneTab.Home,
    val destinations: Map<PhoneTab, PhoneDestination> = emptyMap(),
) : Serializable {
    val current: PhoneDestination get() = destination(tab)

    fun destination(tab: PhoneTab): PhoneDestination = destinations[tab] ?: PhoneDestination(tab)

    fun select(target: PhoneTab, popToRootOnReselect: Boolean = true): PhoneNavigation = when {
        target != tab -> copy(tab = target)
        popToRootOnReselect -> replace(PhoneDestination(tab))
        else -> this
    }

    fun replace(destination: PhoneDestination): PhoneNavigation {
        val next = if (destination.depth == 0) destinations - destination.tab
            else destinations + (destination.tab to destination)
        return copy(destinations = next)
    }

    fun openSidebar(destination: PhoneDestination, key: String): PhoneNavigation =
        replace(destination.copy(sidebarRoot = TabletSidebarRoot(key, destination.depth))).copy(tab = destination.tab)

    fun remove(entry: CatalogEntry): PhoneNavigation {
        val openedFromSidebar = current.sidebarRoot?.key == sidebarPlaylistKey(entry)
        val pruned = copy(destinations = destinations.mapValues { (_, route) ->
            var remaining = route
            while (remaining.collections.any { it.matches(entry) }) remaining = remaining.parent()
            remaining
        }.filterValues { it.depth > 0 })
        return if (openedFromSidebar) {
            pruned.openSidebar(PhoneDestination(PhoneTab.Home), sidebarTabKey(PhoneTab.Home))
        } else pruned
    }

    private companion object {
        const val serialVersionUID = -6368156566399766404L
    }
}

internal fun CatalogEntry.matches(other: CatalogEntry): Boolean =
    provider == other.provider && kind == other.kind && id == other.id && remoteKey == other.remoteKey


internal val CatalogEntry.hasArtistDiscography: Boolean
    get() = kind == CatalogKind.Artists

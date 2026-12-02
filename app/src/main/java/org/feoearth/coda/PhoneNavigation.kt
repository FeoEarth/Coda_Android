package org.feoearth.coda

import java.io.Serializable

internal data class PhoneDestination(
    val tab: PhoneTab,
    val page: PhonePage? = null,
    val collection: CatalogEntry? = null,
    val ancestors: List<CatalogEntry>? = null,
) : Serializable {
    val collections: List<CatalogEntry> get() = ancestors.orEmpty() + listOfNotNull(collection)
    val depth: Int get() = (if (page != null) 1 else 0) + collections.size
    val collectionStateKey: String? get() = collection?.let(::stateKey)
    val collectionStateKeys: List<String> get() = collections.map(::stateKey)

    private fun stateKey(entry: CatalogEntry) =
        "$tab/$page/${entry.provider}/${entry.kind}/${entry.id}/${entry.remoteKey}"

    fun openRelated(entry: CatalogEntry): PhoneDestination {
        val trail = collections
        val existing = trail.indexOfLast { it.matches(entry) }
        val prefix = if (existing >= 0) trail.take(existing) else trail
        return copy(collection = entry, ancestors = prefix.takeIf { it.isNotEmpty() })
    }

    fun parent(): PhoneDestination {
        val trail = ancestors.orEmpty()
        return if (collection != null) copy(collection = trail.lastOrNull(), ancestors = trail.dropLast(1).takeIf { it.isNotEmpty() })
        else copy(page = null)
    }

    private companion object {
        const val serialVersionUID = 3032187349112933654L
    }
}

internal data class PhoneNavigation(
    val tab: PhoneTab = PhoneTab.Home,
    val destinations: Map<PhoneTab, PhoneDestination> = emptyMap(),
) : Serializable {
    val current: PhoneDestination get() = destinations[tab] ?: PhoneDestination(tab)

    fun select(target: PhoneTab): PhoneNavigation =
        if (target == tab) replace(PhoneDestination(tab)) else copy(tab = target)

    fun replace(destination: PhoneDestination): PhoneNavigation {
        val next = if (destination.depth == 0) destinations - destination.tab
            else destinations + (destination.tab to destination)
        return copy(destinations = next)
    }

    fun remove(entry: CatalogEntry): PhoneNavigation = copy(destinations = destinations.mapValues { (_, route) ->
        var remaining = route
        while (remaining.collections.any { it.matches(entry) }) remaining = remaining.parent()
        remaining
    }.filterValues { it.depth > 0 })

    private companion object {
        const val serialVersionUID = -6368156566399766404L
    }
}

internal fun CatalogEntry.matches(other: CatalogEntry): Boolean =
    provider == other.provider && kind == other.kind && id == other.id && remoteKey == other.remoteKey


internal val CatalogEntry.hasArtistDiscography: Boolean
    get() = kind == CatalogKind.Artists && provider != MusicProvider.Kugou

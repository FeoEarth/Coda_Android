package org.feoearth.coda

import java.io.Serializable

internal data class PhoneDestination(
    val tab: PhoneTab,
    val page: PhonePage? = null,
    val collection: CatalogEntry? = null,
) : Serializable {
    val depth: Int get() = (if (page != null) 1 else 0) + (if (collection != null) 1 else 0)
    val collectionStateKey: String? get() = collection?.let {
        "$tab/$page/${it.provider}/${it.kind}/${it.id}/${it.remoteKey}"
    }

    fun parent(): PhoneDestination = if (collection != null) copy(collection = null) else copy(page = null)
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
        if (route.collection?.matches(entry) == true) route.parent() else route
    }.filterValues { it.depth > 0 })
}

internal fun CatalogEntry.matches(other: CatalogEntry): Boolean =
    provider == other.provider && kind == other.kind && id == other.id && remoteKey == other.remoteKey

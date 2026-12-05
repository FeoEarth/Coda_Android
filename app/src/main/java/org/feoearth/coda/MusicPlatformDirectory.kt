package org.feoearth.coda

/** Page selection, account activation and the default request are separate choices. */
internal data class PlatformDirectory(
    val order: List<MusicProvider> = MusicProvider.entries,
    val disabled: Set<MusicProvider> = emptySet(),
    val guests: Set<MusicProvider> = emptySet(),
    val pageFilter: MusicProvider? = null,
) {
    fun activeAccounts(accounts: List<SavedMusicAccount>) = order.mapNotNull { provider ->
        accounts.firstOrNull { it.provider == provider && it.active && provider !in disabled }
    }

    fun browsingProviders(accounts: List<SavedMusicAccount>): List<MusicProvider> {
        val signedIn = activeAccounts(accounts).mapTo(mutableSetOf(), SavedMusicAccount::provider)
        return order.filter { it !in disabled && (it in signedIn || it in guests) }
    }

    fun defaultRequest(accounts: List<SavedMusicAccount>): MusicRequestContext {
        val account = activeAccounts(accounts).firstOrNull()
        return if (account != null) MusicRequestContext(account.provider, account.id)
        else MusicRequestContext(order.firstOrNull { it in guests && it !in disabled } ?: MusicProvider.Netease, null)
    }

    fun enabled(account: SavedMusicAccount) = account.active && account.provider !in disabled
    fun guestEnabled(provider: MusicProvider) = provider in guests && provider !in disabled

    fun setEnabled(provider: MusicProvider, enabled: Boolean) =
        copy(disabled = if (enabled) disabled - provider else disabled + provider)

    fun toggleGuest(provider: MusicProvider): PlatformDirectory = if (guestEnabled(provider)) copy(guests = guests - provider)
        else copy(guests = guests + provider, disabled = disabled - provider)

    fun move(provider: MusicProvider, offset: Int): PlatformDirectory {
        val index = order.indexOf(provider)
        if (index < 0) return this
        val target = (index + offset).coerceIn(order.indices)
        return copy(order = order.toMutableList().apply { removeAt(index); add(target, provider) })
    }

    companion object {
        fun normalize(saved: List<String>): List<MusicProvider> =
            (saved.mapNotNull { name -> MusicProvider.entries.firstOrNull { it.name.equals(name, true) } } + MusicProvider.entries)
                .distinct()
    }
}

internal data class MusicRequestContext(val provider: MusicProvider, val accountID: String?)

internal enum class PlatformCapability {
    Login, UserPlaylists, Search, Suggestions, Charts, Playback, Lyrics, Comments, Cloud, RecentPlays
}

/** Capabilities of the Android adapters. Search endpoints stay independent of account activation. */
internal object MusicPlatformCapabilities {
    fun supports(provider: MusicProvider, capability: PlatformCapability): Boolean = when (capability) {
        PlatformCapability.Search -> provider != MusicProvider.Qishui
        PlatformCapability.Cloud -> provider == MusicProvider.Netease || provider == MusicProvider.QQ
        PlatformCapability.RecentPlays -> provider.hasOnlineHistory
        PlatformCapability.Charts -> provider.hasCharts
        else -> true
    }
}

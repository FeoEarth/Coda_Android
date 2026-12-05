package org.feoearth.coda

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class MusicAccounts(
    private val vault: AccountVault,
    private val preferences: SharedPreferences,
    private val scope: CoroutineScope,
) {
    private val mutations = Mutex()
    private val membershipChecks = mutableSetOf<Pair<MusicProvider, String>>()
    private val expired = mutableStateMapOf<MusicProvider, String>()
    private var switchJob: Job? = null
    var directory by mutableStateOf(restoreDirectory())
        private set
    var initialized by mutableStateOf(false)
        private set
    var saved by mutableStateOf<List<SavedMusicAccount>>(emptyList())
        private set
    val statuses = mutableStateMapOf<Pair<MusicProvider, String>, MusicAccountStatus>()
    var transferStatus by mutableStateOf<String?>(null)
        private set
    var switching by mutableStateOf(false)
        private set
    val busy get() = switching || transferring
    var transferring by mutableStateOf(false)
        private set

    private val liveAccounts get() = saved.filterNot { expired[it.provider] == it.id }
    val enabledAccounts get() = directory.activeAccounts(liveAccounts)
    val defaultRequest get() = directory.defaultRequest(liveAccounts)
    val pageProvider get() = directory.pageFilter ?: directory.browsingProviders(liveAccounts).firstOrNull() ?: defaultRequest.provider
    val browsingProviders get() = directory.browsingProviders(liveAccounts)

    fun requestContext(provider: MusicProvider): MusicRequestContext = MusicRequestContext(provider,
        directory.activeAccounts(liveAccounts).firstOrNull { it.provider == provider }?.id)

    fun filter(provider: MusicProvider?) = persist(directory.copy(pageFilter = provider))
    fun move(provider: MusicProvider, by: Int) = persist(directory.move(provider, by))
    fun guest(provider: MusicProvider) = persist(directory.toggleGuest(provider))
    fun enable(provider: MusicProvider) {
        expired.remove(provider)
        persist(directory.setEnabled(provider, true))
    }

    fun markExpired(provider: MusicProvider, id: String?) {
        if (id != null) expired[provider] = id
    }

    suspend fun saveLogin(provider: MusicProvider, activate: Boolean, save: () -> Unit) = mutations.withLock {
        withContext(Dispatchers.IO) { save() }
        if (activate) enable(provider)
        reloadLocked()
    }

    suspend fun clearActive(provider: MusicProvider) = mutations.withLock {
        withContext(Dispatchers.IO) { vault.clear(provider) }
        expired.remove(provider)
        reloadLocked()
    }

    suspend fun reload() = mutations.withLock { reloadLocked() }

    private suspend fun reloadLocked() {
        saved = withContext(Dispatchers.IO) { vault.savedAccounts() }
        val keys = saved.map { it.provider to it.id }.toSet()
        statuses.keys.retainAll(keys)
        initialized = true
    }

    fun switch(provider: MusicProvider, id: String?, toggle: Boolean,
        apply: (Map<String, String>) -> Unit, failed: () -> Unit) {
        if (switchJob?.isActive == true || transferring) return
        switching = true
        switchJob = scope.launch {
            try {
                mutations.withLock {
                    val current = saved.firstOrNull { it.provider == provider && it.id == id }
                    if (toggle && current != null && directory.enabled(current)) {
                        persist(directory.setEnabled(provider, false))
                        return@withLock
                    }
                    if (id == null && toggle) {
                        guest(provider)
                        return@withLock
                    }
                    val session = withContext(Dispatchers.IO) { vault.attach(provider, id) }
                    if (id != null) enable(provider) else if (!directory.guestEnabled(provider)) guest(provider)
                    reloadLocked()
                    apply(session)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed()
            } finally {
                switching = false
            }
        }
    }

    suspend fun refreshStatuses(accounts: List<SavedMusicAccount>) {
        for (item in accounts) {
            val key = item.provider to item.id
            if (!membershipChecks.add(key)) continue
            val previous = statuses[key]
            statuses[key] = MusicAccountStatus(AccountValidity.Checking, previous?.membership)
            try {
                val status = withContext(Dispatchers.IO) {
                    val credentials = vault.credentialsFor(item)
                    if (credentials.isEmpty()) MusicAccountStatus(AccountValidity.Expired)
                    else AccountMembership.status(item, credentials).takeIf { vault.credentialsFor(item) == credentials }
                }
                if (status != null) {
                    val latest = saved.firstOrNull { it.provider == item.provider && it.id == item.id }
                    if (latest != null) statuses[key] = status
                    if (latest?.active == true) {
                        if (status.validity == AccountValidity.Expired) markExpired(item.provider, item.id)
                        if (status.validity == AccountValidity.Valid && expired[item.provider] == item.id) expired.remove(item.provider)
                    }
                }
            } finally {
                if (statuses[key]?.validity == AccountValidity.Checking) {
                    if (previous != null) statuses[key] = previous else statuses.remove(key)
                }
                membershipChecks.remove(key)
            }
        }
    }

    fun export(copy: (String) -> Unit) = transfer {
        copy(withContext(Dispatchers.IO) { vault.exportLoginData() })
        "登录数据已复制到剪贴板"
    }

    fun import(value: CharSequence?) = transfer {
        val count = withContext(Dispatchers.IO) { vault.importLoginData(value) }
        reloadLocked()
        if (count > 0) "已导入 ${count} 个账号，可在列表中启用" else "当前账号已登录，无需重复导入"
    }

    fun removeSaved(item: SavedMusicAccount) = transfer {
        withContext(Dispatchers.IO) { vault.remove(item.provider, item.id) }
        reloadLocked()
        null
    }

    private fun transfer(operation: suspend () -> String?) {
        if (transferring || switchJob?.isActive == true) return
        transferring = true
        scope.launch {
            try {
                transferStatus = mutations.withLock { operation() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                transferStatus = error.localizedMessage ?: "处理登录数据失败"
            } finally {
                transferring = false
            }
        }
    }

    private fun restoreDirectory(): PlatformDirectory {
        val legacy = MusicProvider.entries.firstOrNull { it.name == preferences.getString("browse-provider", null) }
        fun providers(key: String) = preferences.getStringSet(key, emptySet()).orEmpty().mapNotNull { name ->
            MusicProvider.entries.firstOrNull { it.name == name }
        }.toSet()
        return PlatformDirectory(
            order = PlatformDirectory.normalize(preferences.getString(OrderKey, "").orEmpty().split(',')),
            disabled = providers(DisabledKey),
            guests = if (preferences.contains(GuestsKey)) providers(GuestsKey) else setOf(legacy ?: MusicProvider.Netease),
            pageFilter = if (preferences.contains(FilterKey)) MusicProvider.entries.firstOrNull { it.name == preferences.getString(FilterKey, null) }
                else legacy,
        )
    }

    private fun persist(next: PlatformDirectory) {
        if (directory == next) return
        preferences.edit {
            putString(OrderKey, next.order.joinToString(",") { it.name })
            putStringSet(DisabledKey, next.disabled.mapTo(mutableSetOf()) { it.name })
            putStringSet(GuestsKey, next.guests.mapTo(mutableSetOf()) { it.name })
            putString(FilterKey, next.pageFilter?.name.orEmpty())
        }
        directory = next
    }

    private companion object {
        const val OrderKey = "music-platform-order-v1"
        const val DisabledKey = "music-disabled-platforms-v1"
        const val GuestsKey = "music-guest-platforms-v1"
        const val FilterKey = "music-page-filter-v1"
    }
}

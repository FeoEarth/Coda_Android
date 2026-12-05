package org.feoearth.coda

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

internal const val DEFAULT_QISHUI_SIGNER = "https://signer.lingchuanbio.com/sign"
internal const val DEFAULT_QISHUI_SIGNER_TOKEN = "b356ad402bc31ee9e5a99cfdbf41eaa39961a562251c3359"
private const val SIGNER_DISCLOSURE_VERSION = 1

internal enum class SignerPurpose(val title: String) {
    Search("匿名搜索"),
    Account("当前汽水账号的签名请求"),
}

internal enum class SignerPermission { Undecided, Allowed, Denied }

internal data class SignerPolicy(
    val endpoint: String = DEFAULT_QISHUI_SIGNER,
    val search: SignerPermission = SignerPermission.Undecided,
    val accounts: Map<String, SignerPermission> = emptyMap(),
    val revision: Long = 0,
) {
    val provider: String get() = if (endpoint == DEFAULT_QISHUI_SIGNER) "SodaM 预设签名服务"
        else endpoint.toHttpUrlOrNull()?.host.orEmpty()

    fun permission(purpose: SignerPurpose, account: String?): SignerPermission =
        if (purpose == SignerPurpose.Search) search else accounts[account] ?: SignerPermission.Undecided

    fun decision(purpose: SignerPurpose, account: String?, value: SignerPermission): SignerPolicy =
        when (purpose) {
            SignerPurpose.Search -> copy(search = value, revision = revision + 1)
            SignerPurpose.Account -> copy(accounts = accounts + (requireNotNull(account) to value), revision = revision + 1)
        }
}

internal fun signerEndpoint(raw: String): HttpUrl? = raw.trim().takeIf { it.length <= 1024 }
    ?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }

internal fun migratedSignerEndpoint(raw: String?): String =
    raw?.let(::signerEndpoint)?.toString() ?: DEFAULT_QISHUI_SIGNER

internal class SignerConsentRequired(val purpose: SignerPurpose) : IOException("请在「第三方服务」中授权${purpose.title}")
internal class SignerConfigurationChanged : IOException("汽水登录或签名授权已变更")
internal class SignerServiceFailure(message: String) : IOException(message)

internal interface SignerAccess {
    fun acquire(purpose: SignerPurpose, account: String?): SignerGrant
    fun check(grant: SignerGrant)
    fun begin(grant: SignerGrant, call: Call)
    fun end(call: Call)
}

internal data class SignerGrant(val endpoint: String, val token: String?, val revision: Long,
    val purpose: SignerPurpose, val account: String?)

internal object ThirdPartyServices : SignerAccess {
    private val changes = MutableStateFlow(SignerPolicy())
    val policy = changes.asStateFlow()
    private var application: Context? = null
    private var accessToken: String? = null
    private val active = linkedMapOf<Call, SignerGrant>()
    private val permissions = mutableMapOf<Pair<SignerPurpose, String?>, Long>()
    private var counter = 0L
    private var endpointRevision = 0L
    private var accountRevision = 0L

    @Synchronized
    fun configure(context: Context) {
        if (application != null) return
        val app = context.applicationContext
        val preferences = app.getSharedPreferences("qishui-signer", Context.MODE_PRIVATE)
        val previous = preferences.getString("endpoint", null)
            ?: app.getSharedPreferences("coda", Context.MODE_PRIVATE).getString("qishui-signer-url", null)
        val endpoint = migratedSignerEndpoint(previous)
        val confirmed = previous == endpoint && preferences.getInt("disclosure", 0) == SIGNER_DISCLOSURE_VERSION
        fun permission(value: String?) = SignerPermission.entries.firstOrNull { it.name == value }
            ?: SignerPermission.Undecided
        accessToken = if (confirmed) AccountVault(app).signerAccessToken(endpoint) else null
        val accounts = if (!confirmed) emptyMap() else preferences.all.entries
            .filter { it.key.startsWith("account.") }
            .associate { it.key.removePrefix("account.") to permission(it.value as? String) }
        application = app
        changes.value = SignerPolicy(endpoint, if (confirmed) permission(preferences.getString("anonymous", null))
            else SignerPermission.Undecided, accounts)
    }

    @Synchronized
    fun decide(purpose: SignerPurpose, account: String?, value: SignerPermission) {
        if (purpose == SignerPurpose.Account) require(!account.isNullOrBlank())
        if (changes.value.permission(purpose, account) == value) return
        permissions[purpose to account] = ++counter
        save(changes.value.decision(purpose, account, value))
    }

    @Synchronized
    fun changeEndpoint(raw: String, customToken: String?) {
        val endpoint = requireNotNull(signerEndpoint(raw)) { "请输入有效的 HTTPS 签名服务地址" }.toString()
        val token = customToken?.trim()?.takeIf(String::isNotEmpty)
        require(token == null || token.length <= 2048 && token.all { it.code in 33..126 }) { "访问令牌格式无效" }
        if (endpoint == changes.value.endpoint && token == accessToken) return
        AccountVault(requireNotNull(application)).storeSignerAccessToken(endpoint, token)
        accessToken = token
        endpointRevision = ++counter
        permissions.clear()
        save(SignerPolicy(endpoint, revision = changes.value.revision + 1))
    }

    @Synchronized
    fun accountChanged() {
        accountRevision = ++counter
        cancelStale()
    }

    @Synchronized
    fun clearAccount(account: String) {
        if (account !in changes.value.accounts) return
        val state = changes.value
        permissions.remove(SignerPurpose.Account to account)
        save(state.copy(accounts = state.accounts - account, revision = state.revision + 1))
    }

    private fun save(next: SignerPolicy) {
        val preferences = requireNotNull(application).getSharedPreferences("qishui-signer", Context.MODE_PRIVATE)
        val editor = preferences.edit().clear().putInt("disclosure", SIGNER_DISCLOSURE_VERSION)
            .putString("endpoint", next.endpoint).putString("anonymous", next.search.name)
        for ((account, decision) in next.accounts) editor.putString("account.$account", decision.name)
        editor.apply()
        changes.value = next
        cancelStale()
    }

    @Synchronized
    override fun acquire(purpose: SignerPurpose, account: String?): SignerGrant {
        val state = changes.value
        if (state.permission(purpose, account) != SignerPermission.Allowed) throw SignerConsentRequired(purpose)
        val token = accessToken ?: DEFAULT_QISHUI_SIGNER_TOKEN.takeIf { state.endpoint == DEFAULT_QISHUI_SIGNER }
        return SignerGrant(state.endpoint, token, revision(purpose, account), purpose, account)
    }

    @Synchronized
    override fun check(grant: SignerGrant) {
        if (!valid(grant)) throw SignerConfigurationChanged()
    }

    private fun valid(grant: SignerGrant): Boolean {
        val state = changes.value
        return state.endpoint == grant.endpoint && revision(grant.purpose, grant.account) == grant.revision &&
            state.permission(grant.purpose, grant.account) == SignerPermission.Allowed
    }

    private fun revision(purpose: SignerPurpose, account: String?) = maxOf(endpointRevision,
        if (purpose == SignerPurpose.Account) accountRevision else 0L, permissions[purpose to account] ?: 0L)

    private fun cancelStale() {
        active.entries.removeAll { (call, grant) ->
            if (valid(grant)) false else { call.cancel(); true }
        }
    }

    @Synchronized
    override fun begin(grant: SignerGrant, call: Call) {
        check(grant)
        active[call] = grant
    }

    @Synchronized
    override fun end(call: Call) { active.remove(call) }
}

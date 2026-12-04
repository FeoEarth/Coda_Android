package org.feoearth.coda

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class SavedMusicAccount(
    val provider: MusicProvider, val id: String, val nickname: String, val avatar: String?, val active: Boolean,
)

internal class AccountVault(context: Context) {
    private val preferences = context.getSharedPreferences("account-vault", Context.MODE_PRIVATE)

    private data class AccountRecord(val credentials: Map<String, String>, val nickname: String, val avatar: String?)
    private data class Accounts(val current: String? = null, val records: Map<String, AccountRecord> = emptyMap())

    fun hasSavedAccount(): Boolean = MusicProvider.entries.any { providerSession(it).isNotEmpty() }

    fun load(): Map<String, String> = providerSession(MusicProvider.Netease)

    fun profile(): NeteaseAccount? = synchronized(ACCOUNT_KEY) {
        val accounts = accounts(MusicProvider.Netease)
        val id = accounts.current?.toLongOrNull()?.takeIf { it > 0 } ?: return@synchronized null
        val record = accounts.records[id.toString()] ?: return@synchronized null
        NeteaseAccount(id, record.nickname, record.avatar)
    }

    private fun read(name: String = "netease"): JSONObject? {
        val value = preferences.getString(name, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            require(bytes.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
        }.getOrNull()
    }

    fun store(cookies: Map<String, String>, profile: NeteaseAccount, activate: Boolean = true) {
        save(MusicProvider.Netease, profile.id.toString(), AccountRecord(cookies, profile.nickname, profile.avatar), activate)
    }

    fun providerSession(provider: MusicProvider): Map<String, String> = synchronized(ACCOUNT_KEY) {
        if (managed(provider)) {
            val accounts = accounts(provider)
            accounts.records[accounts.current]?.credentials.orEmpty()
        } else read(sessionKey(provider))?.asStrings().orEmpty()
    }

    fun storeProvider(provider: MusicProvider, credentials: Map<String, String>, activate: Boolean = true) {
        if (provider == MusicProvider.QQ) {
            val id = requireNotNull(credentials["uin"] ?: credentials["str_musicid"])
            save(provider, id, AccountRecord(credentials, credentials["nickname"].orEmpty(),
                credentials["avatar"]?.takeIf { it.startsWith("https://") }), activate)
        } else storePayload(sessionKey(provider), JSONObject(credentials))
    }

    fun savedAccounts(): List<SavedMusicAccount> = synchronized(ACCOUNT_KEY) {
        listOf(MusicProvider.Netease, MusicProvider.QQ).flatMap { provider ->
            val accounts = accounts(provider)
            accounts.records.map { (id, record) ->
                SavedMusicAccount(provider, id, record.nickname.ifBlank { provider.label }, record.avatar, id == accounts.current)
            }
        }
    }

    fun credentialsFor(item: SavedMusicAccount): Map<String, String> = synchronized(ACCOUNT_KEY) {
        accounts(item.provider).records[item.id]?.credentials.orEmpty()
    }

    fun activate(provider: MusicProvider, id: String?) = synchronized(ACCOUNT_KEY) {
        val group = accounts(provider)
        check(id == null || id in group.records)
        writeAccounts(provider, group.copy(current = id))
    }

    fun remove(provider: MusicProvider, id: String) = synchronized(ACCOUNT_KEY) {
        val group = accounts(provider)
        writeAccounts(provider, Accounts(group.current.takeUnless { it == id }, group.records - id))
    }

    fun updateQQSession(previous: Map<String, String>, renewed: Map<String, String>): Boolean = synchronized(ACCOUNT_KEY) {
        if (providerSession(MusicProvider.QQ) != previous) return@synchronized false
        storeProvider(MusicProvider.QQ, renewed)
        true
    }

    fun updateNeteaseSession(previous: Map<String, String>, renewed: Map<String, String>, profile: NeteaseAccount): Boolean =
        synchronized(ACCOUNT_KEY) {
            val group = accounts(MusicProvider.Netease)
            if (group.current != profile.id.toString() || group.records[group.current]?.credentials != previous) return@synchronized false
            store(renewed, profile)
            true
        }

    fun exportLoginData(): String = synchronized(ACCOUNT_KEY) {
        val entries = JSONArray()
        for (provider in listOf(MusicProvider.Netease, MusicProvider.QQ)) {
            for ((id, record) in accounts(provider).records) {
                val name = provider.name.lowercase(java.util.Locale.ROOT)
                entries.put(JSONObject().put("id", "$name:$id").put("provider", name).put("userID", id)
                    .put("nickname", record.nickname).put("avatarURL", record.avatar).put("credentials", JSONObject(record.credentials)))
            }
        }
        check(entries.length() > 0) { "没有可导出的登录数据" }
        JSONObject().put("format", "coda-login").put("version", 1).put("accounts", entries).toString(2)
    }

    fun importLoginData(value: CharSequence?): Int = synchronized(ACCOUNT_KEY) {
        val decoded = decodeLoginAccounts(value)
        val editor = preferences.edit()
        var count = 0
        for ((provider, records) in decoded.groupBy(ImportedMusicAccount::provider)) {
            val group = accounts(provider)
            val added = records.filter { it.id != group.current }.associate {
                it.id to AccountRecord(it.credentials, it.nickname, it.avatar)
            }
            if (added.isEmpty()) continue
            val document = encodeAccounts(group.copy(records = group.records + added))
            editor.putString(sessionKey(provider), seal(document))
            count += added.size
        }
        check(editor.commit())
        count
    }

    private fun save(provider: MusicProvider, id: String, record: AccountRecord, activate: Boolean) = synchronized(ACCOUNT_KEY) {
        val group = accounts(provider)
        writeAccounts(provider, Accounts(if (activate) id else group.current, group.records + (id to record)))
    }

    private fun accounts(provider: MusicProvider): Accounts {
        val data = read(sessionKey(provider)) ?: return Accounts()
        val records = data.optJSONArray("accounts")
        if (records != null) {
            val entries = records.objects().mapNotNull {
                val id = it.string("id") ?: return@mapNotNull null
                val credentials = it.optJSONObject("credentials")?.asStrings() ?: return@mapNotNull null
                id to AccountRecord(credentials, it.optString("nickname"), it.string("avatar"))
            }.toMap()
            return Accounts(data.string("active")?.takeIf(entries::containsKey), entries)
        }
        val id = if (provider == MusicProvider.Netease) data.string("coda_uid") else data.string("uin", "str_musicid")
        val name = if (provider == MusicProvider.Netease) data.optString("coda_nickname") else data.optString("nickname")
        val avatar = data.string(if (provider == MusicProvider.Netease) "coda_avatar" else "avatar")
            ?.takeIf { it.startsWith("https://") }
        val credentials = data.asStrings().filterKeys { !it.startsWith("coda_") }
        return if (id == null || credentials.isEmpty()) Accounts() else Accounts(id, mapOf(id to AccountRecord(credentials, name, avatar)))
    }

    private fun writeAccounts(provider: MusicProvider, accounts: Accounts) {
        storePayload(sessionKey(provider), encodeAccounts(accounts))
    }

    private fun encodeAccounts(accounts: Accounts): JSONObject {
        val records = JSONArray()
        accounts.records.forEach { (id, record) ->
            records.put(JSONObject().put("id", id).put("nickname", record.nickname)
                .put("avatar", record.avatar).put("credentials", JSONObject(record.credentials)))
        }
        return JSONObject().put("active", accounts.current).put("accounts", records)
    }

    private fun JSONObject.asStrings(): Map<String, String> =
        keys().asSequence().mapNotNull { name -> string(name)?.let { name to it } }.toMap()

    private fun managed(provider: MusicProvider) = provider == MusicProvider.Netease || provider == MusicProvider.QQ

    private fun storePayload(name: String, payload: JSONObject) {
        check(preferences.edit().putString(name, seal(payload)).commit())
    }

    private fun seal(payload: JSONObject): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(payload.toString().toByteArray())
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    fun clear(provider: MusicProvider = MusicProvider.Netease) = synchronized(ACCOUNT_KEY) {
        if (managed(provider)) {
            accounts(provider).current?.let { remove(provider, it) }
        } else {
            check(preferences.edit().remove(sessionKey(provider)).commit())
        }
    }

    private fun sessionKey(provider: MusicProvider) = if (provider == MusicProvider.Netease) "netease" else provider.name

    private fun key(): SecretKey = synchronized(ACCOUNT_KEY) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ACCOUNT_KEY, null) as? SecretKey
        existing ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ACCOUNT_KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private companion object {
        const val ACCOUNT_KEY = "org.feoearth.coda.account.v1"
    }
}

internal data class ImportedMusicAccount(
    val provider: MusicProvider, val id: String, val nickname: String, val avatar: String?, val credentials: Map<String, String>,
)

internal fun decodeLoginAccounts(value: CharSequence?): List<ImportedMusicAccount> {
    fun invalid(): Nothing = throw java.io.IOException("剪贴板中没有有效的 Coda 网易云或 QQ 音乐登录数据")
    if (value.isNullOrBlank() || value.length > 5_000_000) invalid()
    val data = runCatching { JSONObject(value.toString()) }.getOrNull() ?: invalid()
    if (data.optString("format") != "coda-login" || data.optInt("version") != 1) invalid()
    val rows = data.optJSONArray("accounts")?.takeIf { it.length() in 1..100 } ?: invalid()
    val ids = mutableSetOf<String>()
    val accounts = rows.objects().mapNotNull { row ->
        val provider = when (row.optString("provider")) {
            "netease" -> MusicProvider.Netease
            "qq" -> MusicProvider.QQ
            else -> return@mapNotNull null
        }
        val id = row.string("userID") ?: invalid()
        if (row.string("id") != row.optString("provider") + ":" + id || !ids.add(row.optString("id"))) invalid()
        val jar = row.optJSONObject("credentials") ?: invalid()
        val credential = jar.keys().asSequence().mapNotNull { key ->
            jar.string(key)?.takeIf(::qqCookieValue)?.let { key to it }
        }.toMap()
        val nickname = row.optString("nickname", provider.label).take(100)
        val avatar = row.string("avatarURL")?.takeIf { it.startsWith("https://") }
        val validated = if (provider == MusicProvider.Netease) {
            if (id.toLongOrNull()?.let { it > 0 } != true || !credential.containsKey("MUSIC_U")) invalid()
            credential.filterKeys { it in setOf("MUSIC_U", "__csrf", "NMTID", "WNMCID", "JSESSIONID-WYYY", "clientSign", "vipType") }
        } else {
            val qq = QQCredential.parse(credential)?.takeIf { it.id == id } ?: invalid()
            credential + mapOf("uin" to id, "qqmusic_key" to qq.key, "nickname" to nickname) +
                (avatar?.let { mapOf("avatar" to it) } ?: emptyMap())
        }
        ImportedMusicAccount(provider, id, nickname, avatar, validated)
    }
    return accounts.takeIf { it.isNotEmpty() } ?: invalid()
}

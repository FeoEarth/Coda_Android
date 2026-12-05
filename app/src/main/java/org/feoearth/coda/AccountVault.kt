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

    fun signerAccessToken(endpoint: String): String? = synchronized(ACCOUNT_KEY) {
        read("qishui-signer-access")?.takeIf { it.string("endpoint") == endpoint }?.string("token")
    }

    fun storeSignerAccessToken(endpoint: String, token: String?) = synchronized(ACCOUNT_KEY) {
        if (token == null) check(preferences.edit().remove("qishui-signer-access").commit())
        else storePayload("qishui-signer-access", JSONObject().put("token", token).put("endpoint", endpoint))
    }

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
        save(MusicProvider.Netease, profile.id.toString(), StoredAccountRecord(cookies, profile.nickname, profile.avatar), activate)
    }

    fun providerSession(provider: MusicProvider): Map<String, String> = synchronized(ACCOUNT_KEY) {
        val group = accounts(provider)
        group.records[group.current]?.credentials.orEmpty()
    }

    fun storeProvider(provider: MusicProvider, credentials: Map<String, String>, activate: Boolean = true) {
        require(provider != MusicProvider.Netease)
        val id = requireNotNull(provider.accountID(credentials)) { "登录响应缺少账号标识" }
        save(provider, id, StoredAccountRecord(credentials, credentials["nickname"].orEmpty(),
            credentials["avatar"]?.takeIf { it.startsWith("https://") }), activate)
    }

    fun savedAccounts(): List<SavedMusicAccount> = synchronized(ACCOUNT_KEY) {
        MusicProvider.entries.flatMap { provider ->
            val accounts = accounts(provider)
            accounts.records.map { (id, record) ->
                SavedMusicAccount(provider, id, record.nickname.ifBlank { provider.label }, record.avatar, id == accounts.current)
            }
        }
    }

    fun credentialsFor(item: SavedMusicAccount): Map<String, String> = synchronized(ACCOUNT_KEY) {
        accounts(item.provider).records[item.id]?.credentials.orEmpty()
    }

    fun attach(provider: MusicProvider, id: String?): Map<String, String> = synchronized(ACCOUNT_KEY) {
        val group = accounts(provider)
        val session = if (id == null) emptyMap() else requireNotNull(group.records[id]).credentials
        if (group.current != id) writeAccounts(provider, group.copy(current = id))
        session
    }

    fun remove(provider: MusicProvider, id: String) = synchronized(ACCOUNT_KEY) {
        val group = accounts(provider)
        writeAccounts(provider, StoredAccounts(group.current.takeUnless { it == id }, group.records - id))
    }

    fun updateQQSession(previous: Map<String, String>, renewed: Map<String, String>): Boolean = synchronized(ACCOUNT_KEY) {
        if (providerSession(MusicProvider.QQ) != previous) return@synchronized false
        storeProvider(MusicProvider.QQ, renewed)
        true
    }

    fun updateQishuiSession(previous: Map<String, String>, renewed: Map<String, String>): Boolean = synchronized(ACCOUNT_KEY) {
        if (previous["userid"] != renewed["userid"] || providerSession(MusicProvider.Qishui) != previous) return@synchronized false
        storeProvider(MusicProvider.Qishui, renewed)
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
        for (provider in MusicProvider.entries) {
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
                it.id to StoredAccountRecord(it.credentials, it.nickname, it.avatar)
            }
            if (added.isEmpty()) continue
            val document = encodeAccounts(group.copy(records = group.records + added))
            editor.putString(sessionKey(provider), seal(document))
            count += added.size
        }
        check(editor.commit())
        count
    }

    private fun save(provider: MusicProvider, id: String, record: StoredAccountRecord, activate: Boolean) = synchronized(ACCOUNT_KEY) {
        val group = accounts(provider)
        writeAccounts(provider, StoredAccounts(if (activate) id else group.current, group.records + (id to record)))
    }

    private fun accounts(provider: MusicProvider) = decodeStoredAccounts(provider, read(sessionKey(provider)))

    private fun writeAccounts(provider: MusicProvider, accounts: StoredAccounts) {
        storePayload(sessionKey(provider), encodeAccounts(accounts))
    }

    private fun encodeAccounts(accounts: StoredAccounts): JSONObject {
        val records = JSONArray()
        accounts.records.forEach { (id, record) ->
            records.put(JSONObject().put("id", id).put("nickname", record.nickname)
                .put("avatar", record.avatar).put("credentials", JSONObject(record.credentials)))
        }
        return JSONObject().put("active", accounts.current).put("accounts", records)
    }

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
        accounts(provider).current?.let { remove(provider, it) }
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
    fun invalid(): Nothing = throw java.io.IOException("剪贴板中没有有效的 Coda 登录数据")
    if (value.isNullOrBlank() || value.length > 5_000_000) invalid()
    val data = runCatching { JSONObject(value.toString()) }.getOrNull() ?: invalid()
    if (data.optString("format") != "coda-login" || data.optInt("version") != 1) invalid()
    val rows = data.optJSONArray("accounts")?.takeIf { it.length() in 1..100 } ?: invalid()
    val ids = mutableSetOf<String>()
    val accounts = rows.objects().mapNotNull { row ->
        val provider = MusicProvider.entries.firstOrNull { it.name.equals(row.optString("provider"), ignoreCase = true) }
            ?: return@mapNotNull null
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
        } else if (provider == MusicProvider.QQ) {
            val qq = QQCredential.parse(credential)?.takeIf { it.id == id } ?: invalid()
            credential + mapOf("uin" to id, "qqmusic_key" to qq.key, "nickname" to nickname) +
                (avatar?.let { mapOf("avatar" to it) } ?: emptyMap())
        } else {
            if (provider.accountID(credential) != id) invalid()
            if (provider == MusicProvider.Qishui && !Qishui.validToken(credential["sessionid"])) invalid()
            if (provider != MusicProvider.Qishui && credential["token"].isNullOrBlank()) invalid()
            credential + mapOf("nickname" to nickname) + (avatar?.let { mapOf("avatar" to it) } ?: emptyMap())
        }
        ImportedMusicAccount(provider, id, nickname, avatar, validated)
    }
    return accounts.takeIf { it.isNotEmpty() } ?: invalid()
}

internal fun MusicProvider.accountID(credentials: Map<String, String>): String? = when (this) {
    MusicProvider.Netease -> credentials["coda_uid"]
    MusicProvider.QQ -> credentials["uin"] ?: credentials["str_musicid"]
    else -> credentials["userid"]
}?.takeIf { it.isNotBlank() }

internal data class StoredAccountRecord(val credentials: Map<String, String>, val nickname: String, val avatar: String?)
internal data class StoredAccounts(val current: String? = null, val records: Map<String, StoredAccountRecord> = emptyMap())

private fun JSONObject.accountStrings(): Map<String, String> =
    keys().asSequence().mapNotNull { name -> string(name)?.let { name to it } }.toMap()

internal fun decodeStoredAccounts(provider: MusicProvider, data: JSONObject?): StoredAccounts {
    if (data == null) return StoredAccounts()
    val records = data.optJSONArray("accounts")
    if (records != null) {
        val entries = records.objects().mapNotNull {
            val id = it.string("id") ?: return@mapNotNull null
            val credentials = it.optJSONObject("credentials")?.accountStrings() ?: return@mapNotNull null
            id to StoredAccountRecord(credentials, it.optString("nickname"), it.string("avatar"))
        }.toMap()
        return StoredAccounts(data.string("active")?.takeIf(entries::containsKey), entries)
    }
    val id = if (provider == MusicProvider.Netease) data.string("coda_uid") else provider.accountID(data.accountStrings())
    val name = if (provider == MusicProvider.Netease) data.optString("coda_nickname") else data.optString("nickname")
    val avatar = data.string(if (provider == MusicProvider.Netease) "coda_avatar" else "avatar")
        ?.takeIf { it.startsWith("https://") }
    val credentials = data.accountStrings().filterKeys { !it.startsWith("coda_") }
    return if (id == null || credentials.isEmpty()) StoredAccounts() else StoredAccounts(id, mapOf(id to StoredAccountRecord(credentials, name, avatar)))
}

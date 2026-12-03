package org.feoearth.coda

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class AccountVault(context: Context) {
    private val preferences = context.getSharedPreferences("account-vault", Context.MODE_PRIVATE)

    fun hasSavedAccount(): Boolean = MusicProvider.entries.any { preferences.contains(sessionKey(it)) }

    fun load(): Map<String, String> = read()?.let { json ->
        listOf("MUSIC_U", "__csrf").mapNotNull { key -> json.optString(key).takeIf { it.isNotBlank() }
            ?.let { value -> key to value } }.toMap()
    }.orEmpty()

    fun profile(): NeteaseAccount? {
        val json = read() ?: return null
        val id = json.optLong("coda_uid").takeIf { it > 0 } ?: return null
        val avatar = json.optString("coda_avatar").takeIf { it.startsWith("https://") }
        return NeteaseAccount(id, json.optString("coda_nickname"), avatar)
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

    fun store(cookies: Map<String, String>, profile: NeteaseAccount) {
        storePayload("netease", JSONObject(cookies).put("coda_uid", profile.id)
            .put("coda_nickname", profile.nickname).put("coda_avatar", profile.avatar))
    }

    fun providerSession(provider: MusicProvider): Map<String, String> {
        val json = read(provider.name) ?: return emptyMap()
        return buildMap { json.keys().forEach { put(it, json.getString(it)) } }
    }

    fun storeProvider(provider: MusicProvider, credentials: Map<String, String>) {
        storePayload(provider.name, JSONObject(credentials))
    }

    private fun storePayload(name: String, payload: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(payload.toString().toByteArray())
        check(preferences.edit().putString(name, Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)).commit())
    }

    fun clear(provider: MusicProvider = MusicProvider.Netease) {
        check(preferences.edit().remove(sessionKey(provider)).commit())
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

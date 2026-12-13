package com.dsh.mobile

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class WorkspaceProfile(
    val id: String,
    val name: String,
    val endpoint: String,
    val lastUsedAt: Long = 0L
)

/**
 * Stores only HTTPS workspace origins. The profile database is encrypted with
 * an Android Keystore AES-GCM key; the key itself never leaves the device.
 */
class SecureEndpointStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun list(): List<WorkspaceProfile> {
        val encrypted = prefs.getString(KEY_PROFILES, null) ?: return emptyList()
        val json = decrypt(encrypted)
        val array = JSONArray(json)
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val endpoint = normalizeEndpoint(item.optString("endpoint")) ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = item.optString("name").takeIf { it.isNotBlank() } ?: Uri.parse(endpoint).host.orEmpty()
                add(WorkspaceProfile(id, name, endpoint, item.optLong("lastUsedAt")))
            }
        }.take(MAX_PROFILES)
    }

    @Synchronized
    fun save(name: String, endpoint: String): WorkspaceProfile {
        val normalized = normalizeEndpoint(endpoint)
            ?: throw IllegalArgumentException("只允许有效的 HTTPS 工作台地址")
        val cleanName = name.trim().take(MAX_NAME).ifBlank { Uri.parse(normalized).host.orEmpty() }
        val existing = list().firstOrNull { it.endpoint == normalized }
        val profile = WorkspaceProfile(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = cleanName,
            endpoint = normalized,
            lastUsedAt = existing?.lastUsedAt ?: 0L
        )
        val updated = (list().filterNot { it.endpoint == normalized } + profile)
            .takeLast(MAX_PROFILES)
        persist(updated)
        return profile
    }

    @Synchronized
    fun markUsed(id: String) {
        persist(list().map { if (it.id == id) it.copy(lastUsedAt = System.currentTimeMillis()) else it })
    }

    @Synchronized
    fun delete(id: String) {
        persist(list().filterNot { it.id == id })
    }

    @Synchronized
    fun findByEndpoint(endpoint: String): WorkspaceProfile? {
        val normalized = normalizeEndpoint(endpoint) ?: return null
        return list().firstOrNull { it.endpoint == normalized }
    }

    private fun persist(profiles: List<WorkspaceProfile>) {
        val array = JSONArray()
        profiles.forEach { profile ->
            array.put(JSONObject().apply {
                put("id", profile.id)
                put("name", profile.name)
                put("endpoint", profile.endpoint)
                put("lastUsedAt", profile.lastUsedAt)
            })
        }
        val encrypted = encrypt(array.toString())
        check(prefs.edit().putString(KEY_PROFILES, encrypted).commit()) {
            "无法保存工作台连接"
        }
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        return VERSION + Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        require(value.startsWith(VERSION)) { "不支持的连接数据版本" }
        val payload = Base64.decode(value.removePrefix(VERSION), Base64.NO_WRAP)
        require(payload.size > GCM_IV_BYTES) { "连接数据损坏" }
        val iv = payload.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = payload.copyOfRange(GCM_IV_BYTES, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val PREFS = "dsh_secure_connections"
        private const val KEY_PROFILES = "encrypted_profiles"
        private const val KEY_ALIAS = "dsh_mobile_workspace_profiles_v1"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val VERSION = "v1:"
        private const val MAX_PROFILES = 20
        private const val MAX_NAME = 48

        fun normalizeEndpoint(raw: String): String? {
            if (raw.isBlank() || raw.length > 2048) return null
            return try {
                val uri = URI(raw.trim()).normalize()
                if (!uri.scheme.equals("https", ignoreCase = true)) return null
                if (uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
                if (uri.port == 0 || uri.port > 65535) return null
                if (uri.rawQuery != null || uri.rawFragment != null) return null
                val host = uri.host
                val path = (uri.rawPath ?: "/").ifBlank { "/" }
                URI("https", null, host, uri.port, path, null, null)
                    .toASCIIString()
                    .let { if (it.endsWith("/")) it else "$it/" }
            } catch (_: Exception) {
                null
            }
        }
    }
}

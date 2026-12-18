package com.dsh.mobile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

fun interface TaskKeyProvider {
    fun getOrCreateKey(): SecretKey
}

/** AES-GCM envelope for task content. Task ID is authenticated as additional data. */
class TaskPayloadCipher(private val keyProvider: TaskKeyProvider) {
    fun encrypt(taskId: String, plaintext: String): ByteArray {
        require(taskId.isNotBlank() && taskId.length <= MAX_TASK_ID_LENGTH)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider.getOrCreateKey())
        cipher.updateAAD(taskId.toByteArray(StandardCharsets.UTF_8))
        val iv = cipher.iv
        require(iv.size == GCM_IV_LENGTH) { "Unexpected AES-GCM IV length" }
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return ByteBuffer.allocate(2 + iv.size + encrypted.size)
            .put(FORMAT_VERSION.toByte())
            .put(iv.size.toByte())
            .put(iv)
            .put(encrypted)
            .array()
    }

    fun decrypt(taskId: String, envelope: ByteArray): String {
        require(taskId.isNotBlank() && taskId.length <= MAX_TASK_ID_LENGTH)
        require(envelope.size >= 2 + GCM_IV_LENGTH + GCM_TAG_LENGTH_BYTES) {
            "Encrypted task payload is truncated"
        }
        val buffer = ByteBuffer.wrap(envelope)
        val version = buffer.get().toInt() and 0xff
        require(version == FORMAT_VERSION) { "Unsupported encrypted task payload version" }
        val ivLength = buffer.get().toInt() and 0xff
        require(ivLength == GCM_IV_LENGTH && buffer.remaining() >= ivLength + GCM_TAG_LENGTH_BYTES) {
            "Invalid encrypted task payload"
        }
        val iv = ByteArray(ivLength)
        buffer.get(iv)
        val encrypted = ByteArray(buffer.remaining())
        buffer.get(encrypted)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider.getOrCreateKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(taskId.toByteArray(StandardCharsets.UTF_8))
        return String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION = 1
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8
        private const val MAX_TASK_ID_LENGTH = 256
    }
}

/** A non-exportable AES key protected by Android Keystore. */
class AndroidKeystoreTaskKeyProvider : TaskKeyProvider {
    @Synchronized
    override fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "dsh-agent-task-payload-v1"
    }
}

package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.spec.SecretKeySpec

class TaskPayloadCipherTest {
    private val key = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
    private val cipher = TaskPayloadCipher(TaskKeyProvider { key })

    @Test
    fun encryptsAndDecryptsTaskContent() {
        val plaintext = """{"goal":"private source code","steps":[{"instruction":"do not expose"}]}"""
        val encrypted = cipher.encrypt("task-123", plaintext)

        assertNotEquals(plaintext, String(encrypted, Charsets.UTF_8))
        assertEquals(plaintext, cipher.decrypt("task-123", encrypted))
    }

    @Test
    fun usesFreshIvForEveryEncryption() {
        val first = cipher.encrypt("task-123", "same content")
        val second = cipher.encrypt("task-123", "same content")

        assertTrue(!first.contentEquals(second))
        assertEquals("same content", cipher.decrypt("task-123", first))
        assertEquals("same content", cipher.decrypt("task-123", second))
    }

    @Test
    fun configuredPayloadLimitCanBeRaisedAboveDefaultAndIsEnforced() {
        val configured = TaskPayloadCipher(TaskKeyProvider { key }, maxPayloadBytes = 2 * 1024 * 1024)
        val accepted = "x".repeat(1200 * 1024)
        val encrypted = configured.encrypt("task-configured", accepted)
        assertEquals(accepted, configured.decrypt("task-configured", encrypted))

        val oversized = "x".repeat(2 * 1024 * 1024 + 1)
        assertTrue(runCatching { configured.encrypt("task-configured", oversized) }.isFailure)
    }

    @Test
    fun rejectsPayloadsLargerThanOneMiB() {
        val oversized = "x".repeat(1024 * 1024 + 1)
        assertTrue(runCatching { cipher.encrypt("task-large", oversized) }.isFailure)
    }

    @Test
    fun rejectsPayloadTamperingAndTaskIdSwapping() {
        val encrypted = cipher.encrypt("task-a", "sensitive task")
        val modified = encrypted.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }

        assertTrue(runCatching { cipher.decrypt("task-a", modified) }.isFailure)
        assertTrue(runCatching { cipher.decrypt("task-b", encrypted) }.isFailure)
    }
}

package com.dsh.mobile

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class LocalRuntimeBundleVerifierTest {
    private fun digest(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun publishesOnlyVerifiedArchive() {
        val bytes = "verified runtime archive".toByteArray()
        val dir = Files.createTempDirectory("dsh-runtime-test").toFile()
        try {
            val archive = LocalRuntimeArchive("runtime.tar.gz", bytes.size.toLong(), 100, digest(bytes))
            val result = LocalRuntimeBundleVerifier(dir).stageVerified(archive, ByteArrayInputStream(bytes))
            assertTrue(result.isFile)
            assertEquals(bytes.size.toLong(), result.length())
            assertFalse(java.io.File(dir, "staging/runtime.tar.gz.part").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsWrongLengthAndDigestAndDeletesPartial() {
        val bytes = "bad archive".toByteArray()
        val dir = Files.createTempDirectory("dsh-runtime-test").toFile()
        try {
            val archive = LocalRuntimeArchive("runtime.tar.gz", bytes.size.toLong() + 1, 100, digest(bytes))
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeBundleVerifier(dir).stageVerified(archive, ByteArrayInputStream(bytes))
            }
            assertFalse(java.io.File(dir, "staging/runtime.tar.gz.part").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsOversizedInputBeforePublishing() {
        val bytes = ByteArray(16) { 1 }
        val dir = Files.createTempDirectory("dsh-runtime-test").toFile()
        try {
            val archive = LocalRuntimeArchive("runtime.tar.gz", 8, 100, digest(bytes))
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeBundleVerifier(dir).stageVerified(archive, ByteArrayInputStream(bytes))
            }
            assertFalse(java.io.File(dir, "staging/runtime.tar.gz.verified").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}

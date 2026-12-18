package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class LocalRuntimeBundleVerifierTest {
    @Test fun acceptsExactLengthAndDigest() {
        val temp = createTempDir(prefix = "dsh-runtime-verify")
        try {
            val bytes = "runtime bundle".toByteArray()
            val archive = File(temp, "bundle.zip").apply { writeBytes(bytes) }
            val manifest = manifest(bytes)
            val digest = LocalRuntimeBundleVerifier.verify(archive, manifest)
            assertEquals(manifest.sha256, digest)
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun rejectsLengthMismatch() {
        val temp = createTempDir(prefix = "dsh-runtime-size")
        try {
            val archive = File(temp, "bundle.zip").apply { writeText("short") }
            val manifest = manifest("longer bundle".toByteArray())
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeBundleVerifier.verify(archive, manifest)
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun rejectsDigestMismatch() {
        val temp = createTempDir(prefix = "dsh-runtime-digest")
        try {
            val archive = File(temp, "bundle.zip").apply { writeText("tampered") }
            val manifest = manifest("trusted!".toByteArray())
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeBundleVerifier.verify(archive, manifest)
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun manifest(bytes: ByteArray) = LocalRuntimeManifest(
        runtimeVersion = "1.0.0",
        abi = "arm64-v8a",
        nodeVersion = "24.22.3",
        dshVersion = "0.3.0-rc.4",
        downloadUrl = "https://example.com/runtime.zip",
        archiveName = "runtime.zip",
        archiveSizeBytes = bytes.size.toLong(),
        expandedSizeBytes = bytes.size.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        executablePaths = listOf("bin/node", "bin/proot")
    )
}

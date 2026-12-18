package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class LocalRuntimeProcessHostTest {
    private fun manifest() = LocalRuntimeManifest(
        runtimeVersion = "1.0.0",
        abi = "arm64-v8a",
        nodeVersion = "24.0.0",
        dshVersion = "1.0.0",
        downloadUrl = "https://example.com/runtime.zip",
        archiveName = "runtime.zip",
        archiveSizeBytes = 100,
        expandedSizeBytes = 200,
        sha256 = "a".repeat(64),
        executablePaths = listOf("bin/node", "bin/proot")
    )

    @Test fun validatesOnlyManifestExecutablesAndSafeArguments() {
        val root = createTempDir(prefix = "dsh-runtime-host")
        try {
            val bin = File(root, "bin").apply { mkdirs() }
            val node = File(bin, "node").apply { writeText("test") ; setExecutable(true) }
            val selected = LocalRuntimeProcessHost.validateLaunch(
                root, manifest(), "bin/node", listOf("--version"), 18765
            )
            assertEquals(node.canonicalFile, selected)
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeProcessHost.validateLaunch(root, manifest(), "bin/other", emptyList(), 18765)
            }
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeProcessHost.validateLaunch(root, manifest(), "bin/node", listOf("bad\u0000arg"), 18765)
            }
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeProcessHost.validateLaunch(root, manifest(), "bin/node", emptyList(), 80)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun rejectsExecutableSymlinkEscape() {
        val root = createTempDir(prefix = "dsh-runtime-host")
        val outside = createTempFile(prefix = "dsh-outside")
        try {
            val bin = File(root, "bin").apply { mkdirs() }
            val link = File(bin, "node")
            try {
                java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
            } catch (_: Exception) {
                return
            }
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeProcessHost.validateLaunch(root, manifest(), "bin/node", emptyList(), 18765)
            }
        } finally {
            root.deleteRecursively()
            outside.delete()
        }
    }
}

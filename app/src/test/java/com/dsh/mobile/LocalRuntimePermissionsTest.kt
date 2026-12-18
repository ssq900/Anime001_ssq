package com.dsh.mobile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalRuntimePermissionsTest {
    @Test fun marksOnlyManifestExecutablesAsExecutable() {
        val root = createTempDir(prefix = "dsh-runtime-perms")
        try {
            val node = File(root, "bin/node").apply { parentFile?.mkdirs(); writeText("node") }
            val config = File(root, "etc/config.json").apply { parentFile?.mkdirs(); writeText("{}") }
            node.setExecutable(false, false)
            config.setExecutable(false, false)

            val manifest = manifest(listOf("bin/node"))
            val changed = LocalRuntimePermissions.applyExecutables(root, manifest)

            assertTrue(changed.single().canExecute())
            assertFalse(config.canExecute())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun rejectsMissingExecutable() {
        val root = createTempDir(prefix = "dsh-runtime-missing")
        try {
            val manifest = manifest(listOf("bin/node"))
            try {
                LocalRuntimePermissions.applyExecutables(root, manifest)
                throw AssertionError("Expected missing executable rejection")
            } catch (_: IllegalArgumentException) { }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun manifest(paths: List<String>) = LocalRuntimeManifest(
        "1.0.0", "arm64-v8a", "24.22.3", "0.3.0-rc.4",
        "https://example.com/runtime.zip", "runtime.zip", 100, 500,
        "a".repeat(64), paths
    )
}

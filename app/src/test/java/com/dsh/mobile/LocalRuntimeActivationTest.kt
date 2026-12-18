package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalRuntimeActivationTest {
    @Test fun activatesNewVersionAndRollsBackToPrevious() {
        val root = createTempDir(prefix = "dsh-runtime-activation")
        try {
            val first = stage(root, "1.0.0", "first")
            val firstManifest = manifest("1.0.0")
            val activeFirst = LocalRuntimeActivation.activate(root, first, firstManifest)
            assertTrue(activeFirst.isDirectory)
            assertEquals("1.0.0-arm64-v8a", LocalRuntimeActivation.activeRuntime(root)?.name)

            val second = stage(root, "1.1.0", "second")
            LocalRuntimeActivation.activate(root, second, manifest("1.1.0"))
            assertEquals("1.1.0-arm64-v8a", LocalRuntimeActivation.activeRuntime(root)?.name)

            val rolledBack = LocalRuntimeActivation.rollback(root)
            assertEquals("1.0.0-arm64-v8a", rolledBack.name)
            assertEquals("1.0.0-arm64-v8a", LocalRuntimeActivation.activeRuntime(root)?.name)
            assertNotNull(LocalRuntimeActivation.rollback(root))
            assertEquals("1.1.0-arm64-v8a", LocalRuntimeActivation.activeRuntime(root)?.name)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun refusesStagingOutsideRuntimeStagingArea() {
        val root = createTempDir(prefix = "dsh-runtime-stage-boundary")
        try {
            val outside = File(root, "outside").apply { mkdirs() }
            File(outside, "node").writeText("node")
            try {
                LocalRuntimeActivation.activate(root, outside, manifest("1.0.0"))
                throw AssertionError("Expected staging boundary rejection")
            } catch (_: IllegalArgumentException) { }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun stage(root: File, version: String, contents: String): File {
        val staging = File(root, "staging/$version").apply { mkdirs() }
        File(staging, "bin/node").apply { parentFile?.mkdirs(); writeText(contents) }
        return staging
    }

    private fun manifest(version: String) = LocalRuntimeManifest(
        version, "arm64-v8a", "24.22.3", "0.3.0-rc.4",
        "https://example.com/runtime.zip", "runtime.zip", 100, 500,
        "a".repeat(64), listOf("bin/node")
    )
}

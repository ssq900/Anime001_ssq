package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WorkspaceCommandExecutorTest {
    @Test
    fun runsOnlyManifestAllowlistedProgramsWithoutShell() {
        val runtime = Files.createTempDirectory("dsh-runtime").toFile()
        val workspace = Files.createTempDirectory("dsh-workspace").toFile()
        try {
            val bin = File(runtime, "bin").apply { mkdirs() }
            val echo = File(bin, "echo")
            Files.copy(File("/bin/echo").toPath(), echo.toPath())
            echo.setExecutable(true, true)
            val manifest = manifest(listOf("bin/echo"))
            val executor = WorkspaceCommandExecutor(runtime, manifest, workspace)
            val result = executor.execute("echo \"hello world\"")
            assertEquals(0, result.exitCode)
            assertEquals("hello world", result.output.trim())
            assertTrue(runCatching { executor.execute("echo ok; echo injected") }.isFailure)
            assertTrue(runCatching { executor.execute("sh -c id") }.isFailure)
            assertTrue(runCatching { executor.execute("printf hello") }.isFailure)
        } finally {
            runtime.deleteRecursively()
            workspace.deleteRecursively()
        }
    }

    private fun manifest(paths: List<String>) = LocalRuntimeManifest(
        runtimeVersion = "1.0.0",
        abi = "arm64-v8a",
        nodeVersion = "20.0.0",
        dshVersion = "1.0.0",
        downloadUrl = "https://example.invalid/runtime.zip",
        archiveName = "runtime.zip",
        archiveSizeBytes = 1,
        expandedSizeBytes = 1,
        sha256 = "a".repeat(64),
        executablePaths = paths
    )
}

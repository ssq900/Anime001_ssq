package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WorkspaceFileServiceTest {
    @Test
    fun createsReadsAndAtomicallyUpdatesWorkspaceFile() {
        val root = Files.createTempDirectory("dsh-workspace").toFile()
        try {
            java.io.File(root, "notes").mkdirs()
            val service = WorkspaceFileService(root)
            service.write("notes/todo.txt", "first", createOnly = true)
            val hash = service.sha256("notes/todo.txt")
            assertEquals("first", service.read("notes/todo.txt"))
            service.write("notes/todo.txt", "second", expectedSha256 = hash)
            assertEquals("second", service.read("notes/todo.txt"))
            assertTrue(service.list("notes").any { it.name == "todo.txt" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsStaleWritesAndCreateOnlyOverwrite() {
        val root = Files.createTempDirectory("dsh-workspace").toFile()
        try {
            val service = WorkspaceFileService(root)
            service.write("file.txt", "one", createOnly = true)
            val oldHash = service.sha256("file.txt")
            service.write("file.txt", "two", expectedSha256 = oldHash)
            val stale = runCatching {
                service.write("file.txt", "three", expectedSha256 = oldHash)
            }
            assertTrue(stale.isFailure)
            val duplicate = runCatching { service.write("file.txt", "replace", createOnly = true) }
            assertTrue(duplicate.isFailure)
            assertEquals("two", service.read("file.txt"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsTraversalAndSymlinkEscape() {
        val root = Files.createTempDirectory("dsh-workspace").toFile()
        val outside = Files.createTempDirectory("dsh-outside").toFile()
        try {
            java.io.File(outside, "secret.txt").writeText("secret")
            Files.createSymbolicLink(
                java.io.File(root, "outside-link").toPath(),
                outside.toPath()
            )
            val service = WorkspaceFileService(root)
            assertTrue(runCatching { service.read("../secret.txt") }.isFailure)
            assertTrue(runCatching { service.read("outside-link/secret.txt") }.isFailure)
        } finally {
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun readRejectsFileLargerThanCallerLimit() {
        val root = Files.createTempDirectory("dsh-workspace-read-limit").toFile()
        try {
            val service = WorkspaceFileService(root)
            service.write("large.txt", "1234567890", createOnly = true)
            assertTrue(runCatching { service.read("large.txt", maxBytes = 4) }.isFailure)
            assertEquals("1234567890", service.read("large.txt", maxBytes = 10))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun emptyWorkspaceListsNoFiles() {
        val root = Files.createTempDirectory("dsh-workspace").toFile()
        try {
            assertFalse(WorkspaceFileService(root).list().isNotEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}

package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SecureZipExtractorTest {
    @Test fun extractsNestedFilesIntoNewStagingDirectory() {
        val temp = createTempDir(prefix = "dsh-zip-test")
        try {
            val archive = zip(temp, "rootfs/bin/node" to "binary", "etc/os-release" to "linux")
            val destination = File(temp, "staging")
            val result = SecureZipExtractor().extract(archive, destination)
            assertEquals(2, result.entries)
            assertEquals(12L, result.expandedBytes)
            assertEquals("binary", File(destination, "rootfs/bin/node").readText())
            assertEquals("linux", File(destination, "etc/os-release").readText())
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun rejectsTraversalAndRemovesPartialStaging() {
        val temp = createTempDir(prefix = "dsh-zip-traversal")
        try {
            val archive = zip(temp, "safe/file" to "ok", "../escape" to "bad")
            val destination = File(temp, "staging")
            try {
                SecureZipExtractor().extract(archive, destination)
                throw AssertionError("Expected traversal rejection")
            } catch (_: IllegalArgumentException) {
                assertFalse(File(temp.parentFile, "escape").exists())
                assertFalse(destination.exists())
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun rejectsAbsoluteAndBackslashPaths() {
        listOf("/etc/passwd", "C:/Windows/file", "a\\..\\escape").forEach { name ->
            val temp = createTempDir(prefix = "dsh-zip-path")
            try {
                val archive = zip(temp, name to "x")
                try {
                    SecureZipExtractor().extract(archive, File(temp, "staging"))
                    throw AssertionError("Expected invalid path rejection for $name")
                } catch (_: IllegalArgumentException) {
                    assertTrue(true)
                }
            } finally {
                temp.deleteRecursively()
            }
        }
    }

    @Test fun enforcesExpandedByteLimitAndEntryLimit() {
        val temp = createTempDir(prefix = "dsh-zip-limits")
        try {
            val archive = zip(temp, "one" to "12345", "two" to "67890")
            try {
                SecureZipExtractor(maxExpandedBytes = 8).extract(archive, File(temp, "size"))
                throw AssertionError("Expected expanded-size rejection")
            } catch (_: IllegalArgumentException) { }
            try {
                SecureZipExtractor(maxEntries = 1).extract(archive, File(temp, "entries"))
                throw AssertionError("Expected entry-count rejection")
            } catch (_: IllegalArgumentException) { }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun refusesExistingDestination() {
        val temp = createTempDir(prefix = "dsh-zip-existing")
        try {
            val archive = zip(temp, "file" to "x")
            val destination = File(temp, "staging").apply { mkdirs() }
            try {
                SecureZipExtractor().extract(archive, destination)
                throw AssertionError("Expected existing destination rejection")
            } catch (_: IllegalArgumentException) { }
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun zip(directory: File, vararg entries: Pair<String, String>): File {
        val file = File(directory, "bundle.zip")
        ZipOutputStream(file.outputStream()).use { output ->
            entries.forEach { (name, content) ->
                output.putNextEntry(ZipEntry(name))
                output.write(content.toByteArray(Charsets.UTF_8))
                output.closeEntry()
            }
        }
        return file
    }
}

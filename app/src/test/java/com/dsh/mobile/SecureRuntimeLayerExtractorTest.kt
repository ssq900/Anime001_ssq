package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class SecureRuntimeLayerExtractorTest {
    private val extractor = SecureRuntimeLayerExtractor()

    @Test fun acceptsRegularAndGnuDirectoryNames() {
        assertEquals("usr/bin", extractor.validateArchivePath("usr/bin", false))
        assertEquals("usr/bin", extractor.validateArchivePath("usr/bin/", true))
        assertEquals("etc/resolv.conf", extractor.validateArchivePath("etc/resolv.conf", false))
    }

    @Test fun rejectsTraversalAbsoluteAndAmbiguousPaths() {
        listOf(
            "../outside", "usr/../../outside", "/etc/passwd", "./usr/bin/dsh",
            "usr//bin", "usr/./bin", "usr/bin/", "C:\\Windows\\file"
        ).forEach { path ->
            assertThrows(IOException::class.java) {
                extractor.validateArchivePath(path, false)
            }
        }
        assertThrows(IOException::class.java) {
            extractor.validateArchivePath("../outside/", true)
        }
    }

    @Test fun allowsInRootSymlinksAndRejectsRootEscape() {
        extractor.validateSymlinkTarget("usr/bin/dsh", "../lib/dsh")
        extractor.validateSymlinkTarget("usr/bin/dsh", "/usr/lib/dsh")
        assertThrows(IOException::class.java) {
            extractor.validateSymlinkTarget("usr/bin/dsh", "../../../../tmp/escape")
        }
        assertThrows(IOException::class.java) {
            extractor.validateSymlinkTarget("usr/bin/dsh", "/../../outside")
        }
    }
    @Test fun enforcesBaseExcludesAndHarnessOwnership() {
        val base = OfficialDshRuntimeManifest.Layer(
            name = "base", id = "base-aaaaaaaaaaaa",
            asset = OfficialDshRuntimeManifest.FileAsset("base.tar.zst", 1, "a".repeat(64)),
            compression = "zstd", zstdWindowLog = 27, format = "tar (GNU)",
            unpackedSize = 10, entries = 3, owns = listOf("/"),
            excludes = listOf("/opt/dsh", "/usr/local/bin/dsh")
        )
        val harness = OfficialDshRuntimeManifest.Layer(
            name = "harness", id = "harness-bbbbbbbbbbbb",
            asset = OfficialDshRuntimeManifest.FileAsset("harness.tar.zst", 1, "b".repeat(64)),
            compression = "zstd", zstdWindowLog = 27, format = "tar (GNU)",
            unpackedSize = 10, entries = 5, owns = listOf("/opt/dsh", "/usr/local/bin/dsh"),
            excludes = emptyList()
        )
        extractor.validateOwnership("usr/bin/bash", false, base)
        assertThrows(IOException::class.java) {
            extractor.validateOwnership("opt/dsh/bin/dsh", false, base)
        }
        extractor.validateOwnership("opt", true, harness)
        extractor.validateOwnership("usr/local/bin", true, harness)
        extractor.validateOwnership("opt/dsh/bin/dsh", false, harness)
        extractor.validateOwnership("usr/local/bin/dsh", false, harness)
        assertThrows(IOException::class.java) {
            extractor.validateOwnership("usr/bin/bash", false, harness)
        }
    }

}

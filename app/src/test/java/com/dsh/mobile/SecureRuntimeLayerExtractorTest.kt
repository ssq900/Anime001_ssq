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
        assertThrows(IllegalArgumentException::class.java) {
            extractor.validateArchivePath("../outside/", true)
        }
    }

    @Test fun allowsInRootSymlinksAndRejectsRootEscape() {
        extractor.validateSymlinkTarget("usr/bin/dsh", "../lib/dsh")
        extractor.validateSymlinkTarget("usr/bin/dsh", "/usr/lib/dsh")
        assertThrows(IllegalArgumentException::class.java) {
            extractor.validateSymlinkTarget("usr/bin/dsh", "../../../../tmp/escape")
        }
        assertThrows(IllegalArgumentException::class.java) {
            extractor.validateSymlinkTarget("usr/bin/dsh", "/../../outside")
        }
    }
}

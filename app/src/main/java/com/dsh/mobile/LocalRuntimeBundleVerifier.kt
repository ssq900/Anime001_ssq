package com.dsh.mobile

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Verifies the exact archive length and SHA-256 from an authenticated manifest. */
object LocalRuntimeBundleVerifier {
    private const val BUFFER_SIZE = 64 * 1024

    @JvmStatic
    fun verify(archive: File, manifest: LocalRuntimeManifest): String {
        require(archive.isFile && archive.canRead()) { "Runtime archive is not readable" }
        require(archive.length() == manifest.archiveSizeBytes) { "Runtime archive length mismatch" }

        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        BufferedInputStream(FileInputStream(archive)).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count.toLong()
                require(total <= manifest.archiveSizeBytes) { "Runtime archive exceeds manifest size" }
                digest.update(buffer, 0, count)
            }
        }
        require(total == manifest.archiveSizeBytes) { "Runtime archive length changed during verification" }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        require(actual.equals(manifest.sha256, ignoreCase = true)) { "Runtime archive SHA-256 mismatch" }
        return actual
    }
}

package com.dsh.mobile

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Copies one declared runtime archive into an app-private staging directory and verifies
 * its exact byte count and SHA-256 before publishing it as a verified payload.
 *
 * This class does not extract archives or execute binaries. Those operations must happen
 * only after a separate archive-path validation and transactional installer is available.
 */
class LocalRuntimeBundleVerifier(private val runtimeDirectory: File) {
    fun stageVerified(archive: LocalRuntimeArchive, input: InputStream): File {
        require(archive.assetName.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")))
        require(archive.compressedBytes in 1..LocalRuntimeManifest.MAX_ARCHIVE_BYTES)
        require(archive.sha256.matches(Regex("^[a-f0-9]{64}$")))

        val staging = File(runtimeDirectory, "staging")
        check(staging.exists() || staging.mkdirs()) { "Cannot create runtime staging directory" }
        val stagingRoot = staging.canonicalFile
        val partial = File(staging, "${archive.assetName}.part")
        val verified = File(staging, "${archive.assetName}.verified")
        check(partial.canonicalFile.parentFile == stagingRoot) { "Invalid staging path" }

        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            FileOutputStream(partial, false).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    total += count
                    require(total <= archive.compressedBytes) { "Runtime archive exceeds declared size" }
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
            require(total == archive.compressedBytes) { "Runtime archive size mismatch" }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            require(actual == archive.sha256) { "Runtime archive SHA-256 mismatch" }
            if (verified.exists()) check(verified.delete()) { "Cannot replace previous staged archive" }
            check(partial.renameTo(verified)) { "Cannot publish verified runtime archive" }
            return verified
        } catch (error: Exception) {
            partial.delete()
            throw error
        }
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 64 * 1024
    }
}

package com.dsh.mobile

import org.json.JSONObject
import java.net.URI
import java.security.PublicKey
import java.security.Signature

/**
 * Authenticated metadata for one immutable runtime bundle.
 * The detached ECDSA signature is checked over the exact manifest bytes before JSON parsing.
 */
data class LocalRuntimeManifest(
    val runtimeVersion: String,
    val abi: String,
    val nodeVersion: String,
    val dshVersion: String,
    val downloadUrl: String,
    val archiveName: String,
    val archiveSizeBytes: Long,
    val expandedSizeBytes: Long,
    val sha256: String,
    val executablePaths: List<String>
) {
    companion object {
        private const val MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_EXPANDED_BYTES = 8L * 1024 * 1024 * 1024
        private val VERSION = Regex("^[0-9][0-9A-Za-z.+-]{0,63}$")
        private val SHA256 = Regex("^[a-fA-F0-9]{64}$")
        private val ASSET_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.zip$")

        @JvmStatic
        fun parseSigned(
            manifestBytes: ByteArray,
            signatureBytes: ByteArray,
            publicKey: PublicKey,
            expectedAbi: String
        ): LocalRuntimeManifest {
            require(manifestBytes.isNotEmpty() && manifestBytes.size <= 64 * 1024) {
                "Manifest size is invalid"
            }
            require(signatureBytes.size in 8..256) { "Manifest signature size is invalid" }
            require(expectedAbi == "arm64-v8a" || expectedAbi == "x86_64") {
                "Unsupported device ABI"
            }

            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(manifestBytes)
            require(verifier.verify(signatureBytes)) { "Runtime manifest signature is invalid" }

            val json = JSONObject(String(manifestBytes, Charsets.UTF_8))
            require(json.getInt("schema") == 1) { "Unsupported runtime manifest schema" }
            val runtimeVersion = json.getString("runtimeVersion")
            val abi = json.getString("abi")
            val nodeVersion = json.getString("nodeVersion")
            val dshVersion = json.getString("dshVersion")
            val downloadUrl = json.getString("downloadUrl")
            val archive = json.getJSONObject("archive")
            val archiveName = archive.getString("name")
            val archiveSize = archive.getLong("sizeBytes")
            val expandedSize = archive.getLong("expandedSizeBytes")
            val digest = archive.getString("sha256").lowercase()
            val executableArray = json.getJSONArray("executables")

            require(VERSION.matches(runtimeVersion) && VERSION.matches(nodeVersion) &&
                VERSION.matches(dshVersion)) { "Invalid runtime version field" }
            require(abi == expectedAbi) { "Runtime ABI does not match this device" }
            val uri = URI(downloadUrl)
            require(uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) {
                "Runtime download URL must be HTTPS"
            }
            require(ASSET_NAME.matches(archiveName)) { "Invalid runtime archive name" }
            require(archiveSize in 1..MAX_ARCHIVE_BYTES) { "Runtime archive size is invalid" }
            require(expandedSize in archiveSize..MAX_EXPANDED_BYTES) {
                "Runtime expanded size is invalid"
            }
            require(SHA256.matches(digest)) { "Runtime archive SHA-256 is invalid" }

            require(executableArray.length() in 1..256) { "Runtime executable list is invalid" }
            val executables = ArrayList<String>(executableArray.length())
            for (index in 0 until executableArray.length()) {
                val path = executableArray.getString(index)
                require(isSafeRelativePath(path)) { "Invalid executable path" }
                require(!executables.contains(path)) { "Duplicate executable path" }
                executables.add(path)
            }

            return LocalRuntimeManifest(
                runtimeVersion, abi, nodeVersion, dshVersion, downloadUrl,
                archiveName, archiveSize, expandedSize, digest, executables
            )
        }

        private fun isSafeRelativePath(path: String): Boolean {
            if (path.isBlank() || path.startsWith("/") || path.contains('\\') ||
                path.contains('\u0000') || Regex("^[A-Za-z]:").containsMatchIn(path)) return false
            return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
        }
    }
}

package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject

data class LocalRuntimeArchive(
    val assetName: String,
    val compressedBytes: Long,
    val uncompressedBytes: Long,
    val sha256: String
)

data class LocalRuntimeManifest(
    val schema: Int,
    val runtimeVersion: String,
    val abi: String,
    val dshVersion: String,
    val nodeVersion: String,
    val archives: List<LocalRuntimeArchive>
) {
    companion object {
        private val supportedAbis = setOf("arm64-v8a", "x86_64")
        private val digestPattern = Regex("^[a-fA-F0-9]{64}$")
        private val assetPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

        fun parse(json: JSONObject): LocalRuntimeManifest {
            require(json.optInt("schema", -1) == 1) { "Unsupported runtime manifest schema" }
            val version = json.optString("runtimeVersion").trim()
            val abi = json.optString("abi").trim()
            val dsh = json.optString("dshVersion").trim()
            val node = json.optString("nodeVersion").trim()
            require(version.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$"))) { "Invalid runtime version" }
            require(abi in supportedAbis) { "Unsupported runtime ABI" }
            require(dsh.isNotBlank() && node.isNotBlank()) { "Engine versions are required" }

            val source = json.optJSONArray("archives") ?: throw IllegalArgumentException("Runtime archives are missing")
            require(source.length() in 1..8) { "Invalid runtime archive count" }
            val archives = ArrayList<LocalRuntimeArchive>(source.length())
            for (index in 0 until source.length()) {
                val item = source.optJSONObject(index) ?: throw IllegalArgumentException("Invalid archive entry")
                val name = item.optString("asset").trim()
                val bytes = item.optLong("bytes", -1L)
                val unpacked = item.optLong("uncompressedBytes", -1L)
                val digest = item.optString("sha256").trim()
                require(assetPattern.matches(name) && name != "." && name != "..") { "Invalid archive asset name" }
                require(bytes in 1..MAX_ARCHIVE_BYTES) { "Invalid archive length" }
                require(unpacked in 1..MAX_UNPACKED_BYTES) { "Invalid unpacked size" }
                require(digestPattern.matches(digest)) { "Invalid archive SHA-256" }
                archives += LocalRuntimeArchive(name, bytes, unpacked, digest.lowercase())
            }
            return LocalRuntimeManifest(1, version, abi, dsh, node, archives)
        }

        const val MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024
        const val MAX_UNPACKED_BYTES = 8L * 1024 * 1024 * 1024
    }
}

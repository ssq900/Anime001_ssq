package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalRuntimeManifestTest {
    private fun manifest(
        asset: String = "rootfs-arm64.tar.gz",
        bytes: Long = 1024,
        sha: String = "a".repeat(64),
        abi: String = "arm64-v8a"
    ) = JSONObject()
        .put("schema", 1)
        .put("runtimeVersion", "r1.0.0")
        .put("abi", abi)
        .put("dshVersion", "0.3.0")
        .put("nodeVersion", "24.0.0")
        .put("archives", JSONArray().put(
            JSONObject().put("asset", asset).put("bytes", bytes)
                .put("uncompressedBytes", 4096).put("sha256", sha)
        ))

    @Test fun parsesValidManifest() {
        val parsed = LocalRuntimeManifest.parse(manifest())
        assertEquals("arm64-v8a", parsed.abi)
        assertEquals("rootfs-arm64.tar.gz", parsed.archives.single().assetName)
    }

    @Test fun rejectsPathTraversalAndInvalidDigest() {
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeManifest.parse(manifest(asset = "../payload.tar.gz"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeManifest.parse(manifest(sha = "not-a-hash"))
        }
    }

    @Test fun rejectsUnsupportedAbiAndUnknownSchema() {
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeManifest.parse(manifest(abi = "armeabi-v7a"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeManifest.parse(manifest().put("schema", 99))
        }
    }
}

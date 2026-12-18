package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature

class LocalRuntimeManifestTest {
    @Test fun parsesOnlySignedManifestForExpectedAbi() {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val bytes = manifestJson().toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(keyPair.private)
            update(bytes)
        }
        val manifest = LocalRuntimeManifest.parseSigned(
            bytes, signer.sign(), keyPair.public, "arm64-v8a"
        )
        assertEquals("1.0.0", manifest.runtimeVersion)
        assertEquals("arm64-v8a", manifest.abi)
        assertEquals(listOf("bin/node", "bin/proot"), manifest.executablePaths)
    }

    @Test fun rejectsInvalidSignatureAndWrongAbi() {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val bytes = manifestJson().toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(keyPair.private)
            update(bytes)
        }
        val signature = signer.sign()
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeManifest.parseSigned(bytes, signature, keyPair.public, "x86_64")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeManifest.parseSigned(bytes, byteArrayOf(1, 2, 3), keyPair.public, "arm64-v8a")
        }
    }

    @Test fun rejectsTraversalExecutableAndNonHttpsUrl() {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        listOf(
            manifestJson(executable = "../bin/node"),
            manifestJson(url = "http://example.com/runtime.zip")
        ).forEach { json ->
            val bytes = json.toByteArray(Charsets.UTF_8)
            val signer = Signature.getInstance("SHA256withECDSA").apply {
                initSign(keyPair.private)
                update(bytes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                LocalRuntimeManifest.parseSigned(bytes, signer.sign(), keyPair.public, "arm64-v8a")
            }
        }
    }

    private fun manifestJson(
        executable: String = "bin/node",
        url: String = "https://example.com/runtime.zip"
    ): String = JSONObject()
        .put("schema", 1)
        .put("runtimeVersion", "1.0.0")
        .put("abi", "arm64-v8a")
        .put("nodeVersion", "24.22.3")
        .put("dshVersion", "0.3.0-rc.4")
        .put("downloadUrl", url)
        .put("archive", JSONObject()
            .put("name", "dsh-runtime-arm64.zip")
            .put("sizeBytes", 100L)
            .put("expandedSizeBytes", 500L)
            .put("sha256", "a".repeat(64)))
        .put("executables", JSONArray().put(executable).put("bin/proot"))
        .toString()
}

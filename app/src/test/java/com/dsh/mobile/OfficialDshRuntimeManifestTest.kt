package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class OfficialDshRuntimeManifestTest {
    @Test fun verifiesOfficialEd25519ManifestAndParsesArm64Assets() {
        val (bytes, signature, rawKey) = signedManifest()
        val parsed = OfficialDshRuntimeManifest.verifyAndParseWithKey(
            bytes, signature, "arm64-v8a", "1.1.0", null, false, rawKey
        )
        assertEquals("2026.12.18-1", parsed.releaseId)
        assertEquals(1797610000L, parsed.sequence)
        assertEquals("0.2.2-rc.1", parsed.harnessVersion)
        assertEquals("arm64-v8a", parsed.arch.abi)
        assertEquals(listOf("base", "harness"), parsed.arch.layers.map { it.name })
        assertEquals("libproot.so", parsed.arch.proot[0].installAs)
        assertEquals(27, parsed.arch.layers[0].zstdWindowLog)
    }

    @Test fun rejectsModifiedManifestAndInvalidSignature() {
        val (bytes, signature, rawKey) = signedManifest()
        val modified = bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialDshRuntimeManifest.verifyAndParseWithKey(
                modified, signature, "arm64-v8a", "1.1.0", null, false, rawKey
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialDshRuntimeManifest.verifyAndParseWithKey(
                bytes, Base64.getEncoder().encodeToString(ByteArray(64)),
                "arm64-v8a", "1.1.0", null, false, rawKey
            )
        }
    }

    @Test fun enforcesAbiMinimumAppVersionAndMonotonicSequence() {
        val (bytes, signature, rawKey) = signedManifest()
        assertThrows(IllegalArgumentException::class.java) {
            OfficialDshRuntimeManifest.verifyAndParseWithKey(
                bytes, signature, "x86_64", "1.1.0", null, false, rawKey
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialDshRuntimeManifest.verifyAndParseWithKey(
                bytes, signature, "arm64-v8a", "1.0.9", null, false, rawKey
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialDshRuntimeManifest.verifyAndParseWithKey(
                bytes, signature, "arm64-v8a", "1.1.0", 1797610001L, false, rawKey
            )
        }
        // A lower sequence is accepted only when rollback is explicitly requested.
        assertEquals("2026.12.18-1",
            OfficialDshRuntimeManifest.verifyAndParseWithKey(
                bytes, signature, "arm64-v8a", "1.1.0", 1797610001L, true, rawKey
            ).releaseId)
    }

    @Test fun rejectsLayerDigestIdentityMismatch() {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val rawKey = pair.public.encoded.takeLast(32).toByteArray()
        val json = manifestJson(rawKey).replace("-" + "a".repeat(12), "-cccccccccccc")
        val bytes = json.toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance("Ed25519").run {
            initSign(pair.private)
            update(bytes)
            Base64.getEncoder().encodeToString(sign())
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialDshRuntimeManifest.verifyAndParseWithKey(
                bytes, signature, "arm64-v8a", "1.1.0", null, false, rawKey
            )
        }
    }

    private fun signedManifest(): Triple<ByteArray, String, ByteArray> {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val rawKey = pair.public.encoded.takeLast(32).toByteArray()
        val bytes = manifestJson(rawKey).toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance("Ed25519").run {
            initSign(pair.private)
            update(bytes)
            Base64.getEncoder().encodeToString(sign())
        }
        return Triple(bytes, signature, rawKey)
    }

    private fun manifestJson(rawKey: ByteArray): String {
        val keyId = java.security.MessageDigest.getInstance("SHA-256")
            .digest(rawKey).take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val baseSha = "a".repeat(64)
        val harnessSha = "b".repeat(64)
        fun asset(file: String, sha: String) = JSONObject()
            .put("file", file).put("size", 1024L).put("sha256", sha)
        val base = asset("dsh-runtime-base-arm64-v8a.tar.zst", baseSha)
            .put("name", "base")
            .put("id", "trixie-20261201-node24.22.3-r1-" + baseSha.take(12))
            .put("compression", "zstd").put("zstdWindowLog", 27)
            .put("format", "tar (GNU)").put("unpackedSize", 4096L).put("entries", 120)
            .put("owns", JSONArray().put("/"))
            .put("excludes", JSONArray().put("/opt/dsh").put("/usr/local/bin/dsh"))
        val harness = asset("dsh-runtime-harness-arm64-v8a.tar.zst", harnessSha)
            .put("name", "harness")
            .put("id", "dsh-0.2.2-rc.1-" + harnessSha.take(12))
            .put("compression", "zstd").put("zstdWindowLog", 27)
            .put("format", "tar (GNU)").put("unpackedSize", 2048L).put("entries", 80)
            .put("owns", JSONArray().put("/opt/dsh").put("/usr/local/bin/dsh"))
        val proot = JSONArray()
            .put(asset("android-arm64-v8a-libproot.so", "c".repeat(64)).put("installAs", "libproot.so"))
            .put(asset("android-arm64-v8a-libproot-loader.so", "d".repeat(64)).put("installAs", "libproot-loader.so"))
        return JSONObject()
            .put("schemaVersion", 1)
            .put("releaseId", "2026.12.18-1")
            .put("sequence", 1797610000L)
            .put("createdAt", "2026-12-18T00:00:00Z")
            .put("minAppVersion", "1.1.0")
            .put("signing", JSONObject()
                .put("algorithm", "Ed25519")
                .put("keyId", keyId)
                .put("signatureFile", "manifest.json.sig"))
            .put("assetBaseUrl", "https://github.com/sorsama/dsh-mobile-runtime/releases/download/2026.12.18-1/")
            .put("harness", JSONObject().put("package", "@deepseek-ai/dsh").put("version", "0.2.2-rc.1"))
            .put("node", JSONObject().put("version", "24.22.3").put("home", "/opt/node"))
            .put("runtime", JSONObject()
                .put("entrypoint", "/usr/local/bin/dsh")
                .put("readinessPrefix", "dsh web: http://127.0.0.1:")
                .put("resolvConf", "/etc/resolv.conf")
                .put("fakeProc", JSONArray()
                    .put(JSONObject().put("source", "/opt/dsh-runtime/proc/stat").put("target", "/proc/stat"))
                    .put(JSONObject().put("source", "/opt/dsh-runtime/proc/loadavg").put("target", "/proc/loadavg"))
                    .put(JSONObject().put("source", "/opt/dsh-runtime/proc/uptime").put("target", "/proc/uptime"))))
            .put("archs", JSONObject().put("arm64-v8a", JSONObject()
                .put("debianArch", "arm64").put("proot", proot)
                .put("layers", JSONArray().put(base).put(harness))))
            .toString()
    }
}

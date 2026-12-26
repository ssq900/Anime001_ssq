package com.dsh.mobile

import android.os.Build
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest

/**
 * Parser/verifier for sorsama/dsh-mobile-runtime manifest schema v1.
 *
 * Signature verification is performed over the original bytes before JSON parsing.
 * This deliberately models all downloaded files separately from the two rootfs layers:
 * the PRoot executables are APK-native libraries, not tar members.
 */
data class OfficialDshRuntimeManifest(
    val schemaVersion: Int,
    val releaseId: String,
    val sequence: Long,
    val minAppVersion: String,
    val assetBaseUrl: String,
    val harnessPackage: String,
    val harnessVersion: String,
    val nodeVersion: String,
    val nodeHome: String,
    val entrypoint: String,
    val readinessPrefix: String,
    val fakeProc: List<BindMount>,
    val resolvConf: String,
    val arch: Architecture,
    val permissionDefaultEnv: String? = null,
    val permissionAskValue: String? = null
) {
    data class FileAsset(val file: String, val size: Long, val sha256: String)
    data class Layer(
        val name: String,
        val id: String,
        val asset: FileAsset,
        val compression: String,
        val zstdWindowLog: Int,
        val format: String,
        val unpackedSize: Long,
        val entries: Int,
        val owns: List<String>,
        val excludes: List<String>
    )
    data class ProotAsset(val asset: FileAsset, val installAs: String)
    data class BindMount(val source: String, val target: String)
    data class Architecture(
        val abi: String,
        val debianArch: String,
        val proot: List<ProotAsset>,
        val layers: List<Layer>
    )

    companion object {
        const val MANIFEST_URL =
            "https://github.com/sorsama/dsh-mobile-runtime/releases/latest/download/manifest.json"
        const val PINNED_KEY_ID = "20edea657d2e377a"
        private const val PINNED_RAW_PUBLIC_KEY_BASE64 =
            "RZAmCAbwfFeuxZ4JVxXsgYDS49uOycb4bnjt4DoW00w="
        private const val MAX_MANIFEST_BYTES = 256 * 1024
        private const val MAX_ASSET_BYTES = 3L * 1024 * 1024 * 1024
        private val RELEASE_ID = Regex("^[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}-[0-9]{1,3}$")
        private val VERSION = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?$")
        private val SHA256 = Regex("^[a-f0-9]{64}$")
        private val ASSET_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,180}$")

        /** Production entry point using the public key pinned by the official runtime project. */
        @JvmStatic
        fun verifyAndParse(
            manifestBytes: ByteArray,
            signatureBase64: String,
            expectedAbi: String = Build.SUPPORTED_ABIS.firstOrNull()
                ?: throw IllegalStateException("No supported Android ABI"),
            appVersion: String = BuildConfig.VERSION_NAME,
            installedSequence: Long? = null,
            userRequestedRollback: Boolean = false
        ): OfficialDshRuntimeManifest = verifyAndParseWithKey(
            manifestBytes, signatureBase64, expectedAbi, appVersion,
            installedSequence, userRequestedRollback,
            org.bouncycastle.util.encoders.Base64.decode(PINNED_RAW_PUBLIC_KEY_BASE64)
        )

        /** Visible for deterministic tests; production callers must use verifyAndParse(). */
        internal fun verifyAndParseWithKey(
            manifestBytes: ByteArray,
            signatureBase64: String,
            expectedAbi: String,
            appVersion: String,
            installedSequence: Long?,
            userRequestedRollback: Boolean,
            rawPublicKey: ByteArray
        ): OfficialDshRuntimeManifest {
            require(manifestBytes.isNotEmpty() && manifestBytes.size <= MAX_MANIFEST_BYTES) {
                "Runtime manifest size is invalid"
            }
            require(rawPublicKey.size == 32) { "Ed25519 public key must be 32 bytes" }
            require(expectedAbi == "arm64-v8a" || expectedAbi == "x86_64") {
                "This runtime does not support the device ABI"
            }

            val signatureBytes = try {
                org.bouncycastle.util.encoders.Base64.decode(signatureBase64)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Runtime manifest signature is not valid base64")
            }
            require(signatureBytes.size == 64) { "Ed25519 signature must be 64 bytes" }

            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(rawPublicKey, 0))
            verifier.update(manifestBytes, 0, manifestBytes.size)
            require(verifier.verifySignature(signatureBytes)) {
                "Official runtime manifest signature verification failed"
            }

            // Parse only after the detached signature has been verified.
            val root = JSONObject(String(manifestBytes, Charsets.UTF_8))
            val schema = root.getInt("schemaVersion")
            require(schema == 1) { "Unsupported official runtime manifest schema: $schema" }

            val signing = root.getJSONObject("signing")
            require(signing.getString("algorithm") == "Ed25519") {
                "Unsupported runtime signing algorithm"
            }
            val keyId = signing.getString("keyId")
            val expectedKeyId = MessageDigest.getInstance("SHA-256")
                .digest(rawPublicKey).take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(keyId == expectedKeyId) { "Runtime signing key id mismatch" }
            require(signing.getString("signatureFile") == "manifest.json.sig") {
                "Unexpected runtime signature filename"
            }

            val releaseId = root.getString("releaseId")
            require(RELEASE_ID.matches(releaseId)) { "Invalid runtime release id" }
            val sequence = root.getLong("sequence")
            require(sequence > 0) { "Invalid runtime release sequence" }
            if (installedSequence != null && !userRequestedRollback) {
                require(sequence >= installedSequence) { "Runtime downgrade is not allowed" }
            }

            val minAppVersion = root.getString("minAppVersion")
            require(minAppVersion.length <= 64 && appVersion.length <= 64 &&
                VERSION.matches(minAppVersion) && VERSION.matches(appVersion)) {
                "Invalid application version in runtime manifest"
            }
            require(compareVersion(appVersion, minAppVersion) >= 0) {
                "This runtime requires DSH Mobile $minAppVersion or newer"
            }

            val assetBaseUrl = root.getString("assetBaseUrl")
            val baseUri = URI(assetBaseUrl)
            require(baseUri.scheme.equals("https", true) &&
                !baseUri.host.isNullOrBlank() && baseUri.userInfo == null &&
                baseUri.query == null && baseUri.fragment == null &&
                assetBaseUrl.endsWith("/")) {
                "Runtime asset base URL must be an HTTPS directory URL"
            }

            val harness = root.getJSONObject("harness")
            require(harness.getString("package") == "@deepseek-ai/dsh") {
                "Unexpected DSH harness package"
            }
            val harnessVersion = harness.getString("version")
            require(harnessVersion.isNotBlank() && harnessVersion.length <= 128)

            val node = root.getJSONObject("node")
            val nodeVersion = node.getString("version")
            val nodeHome = node.getString("home")
            require(VERSION.matches(nodeVersion) && nodeHome == "/opt/node") {
                "Unsupported Node.js runtime layout"
            }

            val runtime = root.getJSONObject("runtime")
            val entrypoint = runtime.getString("entrypoint")
            require(entrypoint == "/usr/local/bin/dsh") { "Unexpected DSH entrypoint" }
            val readinessPrefix = runtime.getString("readinessPrefix")
            require(readinessPrefix.startsWith("dsh web: http://127.0.0.1:")) {
                "Unexpected runtime readiness marker"
            }
            val resolvConf = runtime.getString("resolvConf")
            require(resolvConf == "/etc/resolv.conf") { "Unexpected guest resolver path" }

            val fakeProcArray = runtime.getJSONArray("fakeProc")
            require(fakeProcArray.length() in 1..16) { "Invalid fake /proc bind list" }
            val fakeProc = parseFakeProc(fakeProcArray)
            val permissions = runtime.optJSONObject("permissions")
            val permissionDefaultEnv = permissions?.optString("defaultEnv")?.takeIf { it.isNotBlank() }
            val permissionValues = permissions?.optJSONArray("defaultEnvValues")
            val permissionAskValue = if (permissionDefaultEnv != null &&
                permissionValues != null &&
                (0 until permissionValues.length()).any { permissionValues.optString(it) == "ask" }) "ask" else null
            if (permissionDefaultEnv != null) {
                require(Regex("^[A-Z_][A-Z0-9_]{0,63}$").matches(permissionDefaultEnv)) {
                    "Invalid runtime permission environment variable"
                }
            }

            val archs = root.getJSONObject("archs")
            require(archs.has(expectedAbi)) { "No runtime bundle for $expectedAbi" }
            val architecture = parseArchitecture(expectedAbi, archs.getJSONObject(expectedAbi))

            return OfficialDshRuntimeManifest(
                schema, releaseId, sequence, minAppVersion, assetBaseUrl,
                harness.getString("package"), harnessVersion, nodeVersion, nodeHome,
                entrypoint, readinessPrefix, fakeProc, resolvConf, architecture,
                permissionDefaultEnv, permissionAskValue
            )
        }

        private fun parseArchitecture(abi: String, json: JSONObject): Architecture {
            val expectedDebianArch = if (abi == "arm64-v8a") "arm64" else "amd64"
            val debianArch = json.getString("debianArch")
            require(debianArch == expectedDebianArch) { "Runtime Debian architecture mismatch" }

            val prootJson = json.getJSONArray("proot")
            require(prootJson.length() == 2) { "Runtime must contain PRoot and its loader" }
            val proot = ArrayList<ProotAsset>(2)
            val installedNames = HashSet<String>()
            for (i in 0 until prootJson.length()) {
                val item = prootJson.getJSONObject(i)
                val installAs = item.getString("installAs")
                require(installAs == "libproot.so" || installAs == "libproot-loader.so")
                require(installedNames.add(installAs)) { "Duplicate PRoot runtime asset" }
                proot.add(ProotAsset(parseFileAsset(item), installAs))
            }
            require(installedNames == setOf("libproot.so", "libproot-loader.so")) {
                "PRoot executable assets are incomplete"
            }

            val layersJson = json.getJSONArray("layers")
            require(layersJson.length() == 2) { "Runtime must contain base and harness layers" }
            val layers = ArrayList<Layer>(2)
            for (i in 0 until layersJson.length()) {
                val item = layersJson.getJSONObject(i)
                val name = item.getString("name")
                require(name == if (i == 0) "base" else "harness") {
                    "Runtime layers must be ordered base then harness"
                }
                val compression = item.getString("compression")
                val format = item.getString("format")
                require(compression == "zstd" && format == "tar (GNU)") {
                    "Unsupported runtime layer encoding"
                }
                val windowLog = item.getInt("zstdWindowLog")
                require(windowLog in 10..27) { "Unsupported Zstandard window size" }
                val unpackedSize = item.getLong("unpackedSize")
                val entries = item.getInt("entries")
                require(unpackedSize in 1..(8L * 1024 * 1024 * 1024) && entries in 1..500_000) {
                    "Runtime layer expansion limits are invalid"
                }
                val owns = parseGuestPaths(item.getJSONArray("owns"))
                val layerId = item.getString("id")
                val layerAsset = parseFileAsset(item)
                require(layerId.matches(Regex("^[A-Za-z0-9._-]+-[a-f0-9]{12}$")) &&
                    layerId.endsWith("-" + layerAsset.sha256.take(12))) {
                    "Runtime layer id does not match its archive digest"
                }
                val excludes = if (item.has("excludes")) {
                    parseGuestPaths(item.getJSONArray("excludes"))
                } else emptyList()
                require(name != "base" || owns.contains("/")) {
                    "Base layer must own the root filesystem"
                }
                require(name != "harness" ||
                    (owns.contains("/opt/dsh") && owns.contains("/usr/local/bin/dsh"))) {
                    "Harness layer ownership is incomplete"
                }
                layers.add(Layer(
                    name, layerId, layerAsset,
                    compression, windowLog, format, unpackedSize, entries, owns, excludes
                ))
            }
            return Architecture(abi, debianArch, proot, layers)
        }

        private fun parseFileAsset(json: JSONObject): FileAsset {
            val file = json.getString("file")
            require(ASSET_NAME.matches(file) && !file.contains("..")) {
                "Invalid runtime asset filename"
            }
            val size = json.getLong("size")
            require(size in 1..MAX_ASSET_BYTES) { "Runtime asset size is invalid" }
            val sha = json.getString("sha256")
            require(SHA256.matches(sha)) { "Runtime asset SHA-256 is invalid" }
            return FileAsset(file, size, sha)
        }

        private fun parseGuestPaths(array: JSONArray): List<String> {
            require(array.length() in 1..64) { "Invalid runtime path list" }
            val result = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val path = array.getString(i)
                val safePath = path == "/" || (
                    path.startsWith("/") && !path.endsWith("/") && !path.contains("//") &&
                        path.substring(1).split('/').all { it.isNotEmpty() && it != "." && it != ".." }
                    )
                require(safePath && !path.contains('\\') && !path.contains('\u0000')) {
                    "Unsafe guest path in runtime manifest"
                }
                require(result.addUnique(path)) { "Duplicate guest path" }
            }
            return result
        }

        private fun parseFakeProc(array: JSONArray): List<BindMount> {
            val result = ArrayList<BindMount>(array.length())
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val source = item.getString("source")
                val target = item.getString("target")
                require(source.startsWith("/") && target.startsWith("/") &&
                    !source.contains("..") && !target.contains("..")) {
                    "Invalid fake /proc bind path"
                }
                result.add(BindMount(source, target))
            }
            return result
        }

        private fun <T> MutableList<T>.addUnique(value: T): Boolean {
            if (contains(value)) return false
            add(value)
            return true
        }

        private fun compareVersion(left: String, right: String): Int {
            val a = left.substringBefore('-').substringBefore('+').split('.').map { it.toLong() }
            val b = right.substringBefore('-').substringBefore('+').split('.').map { it.toLong() }
            for (i in 0 until maxOf(a.size, b.size)) {
                val av = a.getOrElse(i) { 0L }
                val bv = b.getOrElse(i) { 0L }
                if (av != bv) return av.compareTo(bv)
            }
            return 0
        }
    }
}

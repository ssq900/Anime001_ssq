package com.dsh.mobile

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Downloads only signed rootfs layers. PRoot binaries are intentionally not copied into
 * app-private storage: Android may mount that storage noexec, so they must be APK jniLibs.
 *
 * Call from a worker thread. Every response (including redirects) must remain HTTPS.
 */
class OfficialRuntimeAssetDownloader(
    private val context: Context,
    private val client: OkHttpClient = defaultClient()
) {
    data class DownloadedRelease(
        val manifest: OfficialDshRuntimeManifest,
        val manifestBytes: ByteArray,
        val signatureBase64: String,
        val releaseDirectory: File,
        val layerArchives: List<File>
    )

    fun download(
        abi: String,
        appVersion: String,
        installedSequence: Long? = null,
        allowRollback: Boolean = false,
        onProgress: ((asset: String, downloaded: Long, total: Long) -> Unit)? = null
    ): DownloadedRelease {
        val root = File(context.filesDir, "dsh-runtime/releases").canonicalFile
        if (!root.exists() && !root.mkdirs()) throw IOException("Cannot create runtime download directory")

        val manifestBytes = getBytes(OfficialDshRuntimeManifest.MANIFEST_URL, 256 * 1024)
        val signatureUrl = OfficialDshRuntimeManifest.MANIFEST_URL.substringBeforeLast("/") +
            "/manifest.json.sig"
        val signature = String(getBytes(signatureUrl, 1024), Charsets.US_ASCII).trim()
        val manifest = OfficialDshRuntimeManifest.verifyAndParse(
            manifestBytes, signature, abi, appVersion, installedSequence, allowRollback
        )

        val releaseDir = File(root, manifest.releaseId + "/" + abi).canonicalFile
        require(releaseDir.path.startsWith(root.path + File.separator)) {
            "Runtime release directory escaped private storage"
        }
        if (!releaseDir.exists() && !releaseDir.mkdirs()) {
            throw IOException("Cannot create runtime release directory")
        }
        writeSynced(File(releaseDir, "manifest.json"), manifestBytes)
        writeSynced(File(releaseDir, "manifest.json.sig"), signature.toByteArray(Charsets.US_ASCII))

        // Cache by signed layer identity so releases that keep Debian/Node unchanged do not
        // download the same large base archive again.
        val archives = manifest.arch.layers.map { layer ->
            val layerDir = File(root, "layers/${abi}/${layer.id}").canonicalFile
            require(layerDir.path.startsWith(root.path + File.separator)) {
                "Runtime layer cache path escaped private storage"
            }
            if (!layerDir.exists() && !layerDir.mkdirs()) {
                throw IOException("Cannot create runtime layer cache directory")
            }
            val destination = File(layerDir, layer.asset.file)
            if (destination.isFile && destination.length() == layer.asset.size &&
                sha256(destination) == layer.asset.sha256) {
                destination
            } else {
                downloadAsset(
                    manifest.assetBaseUrl + layer.asset.file,
                    destination, layer.asset.size, layer.asset.sha256, onProgress
                )
            }
        }
        return DownloadedRelease(manifest, manifestBytes, signature, releaseDir, archives)
    }

    private fun getBytes(url: String, maxBytes: Int): ByteArray {
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Runtime server returned HTTP ${response.code}")
            if (!response.request.url.isHttps) throw IOException("Runtime download redirected away from HTTPS")
            val body = response.body ?: throw IOException("Runtime server returned an empty response")
            if (body.contentLength() > maxBytes) throw IOException("Runtime metadata exceeds size limit")
            val output = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > maxBytes) throw IOException("Runtime metadata exceeds size limit")
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        }
    }

    private fun downloadAsset(
        url: String,
        destination: File,
        expectedSize: Long,
        expectedSha256: String,
        onProgress: ((String, Long, Long) -> Unit)?
    ): File {
        val request = Request.Builder().url(url).get().build()
        val part = File(destination.parentFile, destination.name + ".part")
        if (part.exists() && !part.delete()) throw IOException("Cannot clear incomplete runtime download")
        val digest = MessageDigest.getInstance("SHA-256")
        var downloaded = 0L
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Runtime asset returned HTTP ${response.code}")
                if (!response.request.url.isHttps) throw IOException("Runtime asset redirected away from HTTPS")
                val body = response.body ?: throw IOException("Runtime asset response is empty")
                if (body.contentLength() >= 0 && body.contentLength() != expectedSize) {
                    throw IOException("Runtime asset Content-Length does not match signed manifest")
                }
                FileOutputStream(part).use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException("Runtime download cancelled")
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            if (downloaded > expectedSize) throw IOException("Runtime asset exceeds signed size")
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            onProgress?.invoke(destination.name, downloaded, expectedSize)
                        }
                    }
                    output.fd.sync()
                }
            }
            if (downloaded != expectedSize) throw IOException("Runtime asset size does not match signed manifest")
            val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("Runtime asset SHA-256 verification failed")
            }
            if (destination.exists() && !destination.delete()) throw IOException("Cannot replace old runtime asset")
            if (!part.renameTo(destination)) throw IOException("Cannot atomically publish verified runtime asset")
            return destination
        } catch (failure: Throwable) {
            part.delete()
            throw failure
        }
    }

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file, false).use { output -> output.write(bytes); output.fd.sync() }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    companion object {
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.MINUTES)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }
}

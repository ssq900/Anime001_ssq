package com.dsh.mobile

import android.os.Build\nimport kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.PublicKey
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Installs a signed runtime bundle into app-private storage.
 * Call from any coroutine; all network, hashing and extraction work runs on Dispatchers.IO.
 */
class LocalRuntimeInstaller(
    private val runtimeRoot: File,
    private val manifestPublicKey: PublicKey,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(20, TimeUnit.MINUTES)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val onStage: (Stage) -> Unit = {},
    private val onDownloadProgress: (Long, Long) -> Unit = { _, _ -> }
) {
    enum class Stage { VERIFY_MANIFEST, DOWNLOAD, VERIFY_ARCHIVE, EXTRACT, ACTIVATE }

    private val downloadClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun install(manifestBytes: ByteArray, signatureBytes: ByteArray, expectedAbi: String): File =
        withContext(Dispatchers.IO) {
            onStage(Stage.VERIFY_MANIFEST)
            val manifest = LocalRuntimeManifest.parseSigned(
                manifestBytes, signatureBytes, manifestPublicKey, expectedAbi
            )

            require(runtimeRoot.isDirectory || runtimeRoot.mkdirs()) {
                "Cannot create private runtime directory"
            }
            val downloads = File(runtimeRoot, "downloads")
            val stagingRoot = File(runtimeRoot, "staging")
            require(downloads.isDirectory || downloads.mkdirs()) { "Cannot create download directory" }
            require(stagingRoot.isDirectory || stagingRoot.mkdirs()) { "Cannot create staging directory" }

            val token = UUID.randomUUID().toString()
            val archive = File(downloads, token + "-" + manifest.archiveName + ".part")
            val staging = File(stagingRoot, manifest.runtimeVersion + "-" + manifest.abi + "-" + token)

            try {
                onStage(Stage.DOWNLOAD)
                download(manifest, archive)

                onStage(Stage.VERIFY_ARCHIVE)
                LocalRuntimeBundleVerifier.verify(archive, manifest)

                onStage(Stage.EXTRACT)
                val extracted = SecureZipExtractor(
                    maxExpandedBytes = manifest.expandedSizeBytes
                ).extract(archive, staging)
                require(extracted.expandedBytes == manifest.expandedSizeBytes) {
                    "Runtime expanded size does not match signed manifest"
                }

                onStage(Stage.ACTIVATE)
                LocalRuntimeActivation.activate(runtimeRoot, staging, manifest)
            } catch (failure: Exception) {
                staging.deleteRecursively()
                throw failure
            } finally {
                archive.delete()
            }
        }

    private fun download(manifest: LocalRuntimeManifest, destination: File) {
        val request = Request.Builder()
            .url(manifest.downloadUrl)
            .header("Accept", "application/zip")
            .get()
            .build()
        downloadClient.newCall(request).execute().use { response ->
            if (response.code != 200) throw IOException("Runtime download failed: HTTP " + response.code)
            val body = response.body ?: throw IOException("Runtime download response is empty")
            val declaredLength = body.contentLength()
            if (declaredLength >= 0 && declaredLength != manifest.archiveSizeBytes) {
                throw IOException("Runtime download Content-Length mismatch")
            }

            var received = 0L
            BufferedInputStream(body.byteStream()).use { input ->
                FileOutputStream(destination, false).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count.toLong()
                        if (received > manifest.archiveSizeBytes) {
                            throw IOException("Runtime download exceeds signed size")
                        }
                        output.write(buffer, 0, count)
                        onDownloadProgress(received, manifest.archiveSizeBytes)
                    }
                    output.fd.sync()
                }
            }
            if (received != manifest.archiveSizeBytes) {
                throw IOException("Runtime download ended before expected size")
            }
        }
    }
}

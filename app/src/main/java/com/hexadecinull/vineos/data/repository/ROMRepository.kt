package com.hexadecinull.vineos.data.repository

import android.content.Context
import android.net.Uri
import com.hexadecinull.vineos.data.models.DownloadProgress
import com.hexadecinull.vineos.data.models.ROMDownloadState
import com.hexadecinull.vineos.data.models.ROMImage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Singleton
class ROMRepository @Inject constructor(@ApplicationContext private val context: Context, private val httpClient: OkHttpClient) {
    private val romsDir = File(context.filesDir, "roms").also { it.mkdirs() }
    private val localRomsFile = File(romsDir, "local_roms.json")
    private val json = Json { ignoreUnknownKeys = true }

    private val _manifestRoms = MutableStateFlow<List<ROMImage>>(emptyList())
    private val _localRoms = MutableStateFlow(loadLocalRoms())
    val roms: Flow<List<ROMImage>> = combine(_manifestRoms, _localRoms) { manifest, local -> mergeCatalog(manifest, local) }

    private val _downloadProgress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloadProgress: Flow<Map<String, DownloadProgress>> = _downloadProgress.asStateFlow()

    suspend fun fetchManifest(): Result<List<ROMImage>> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(MANIFEST_URL).build()
            val body = httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("网络请求失败（HTTP ${response.code}）")
                response.body.string()
            }
            val manifest = json.decodeFromString<ROMManifest>(body)
            val enriched = manifest.roms.map { rom ->
                val localFile = File(romsDir, "${rom.id}.vrom")
                rom.copy(
                    localPath = if (localFile.exists()) localFile.absolutePath else null,
                    isDownloaded = localFile.exists() && verifyFile(localFile, rom.sha256),
                    downloadState = when {
                        localFile.exists() && verifyFile(localFile, rom.sha256) -> ROMDownloadState.READY
                        localFile.exists() -> ROMDownloadState.CORRUPTED
                        else -> ROMDownloadState.NOT_DOWNLOADED
                    },
                )
            }
            _manifestRoms.value = enriched
            enriched
        }
    }

    suspend fun download(rom: ROMImage, onProgress: (DownloadProgress) -> Unit): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (rom.downloadUrl.isBlank()) error("该 ROM 尚未配置下载源，请从本地导入 system.img 或 ROM.zip 镜像")
            val dest = File(romsDir, "${rom.id}.vrom")
            updateProgress(rom.id, 0L, rom.sizeBytes, ROMDownloadState.DOWNLOADING)

            val request = Request.Builder().url(rom.downloadUrl).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("网络请求失败（HTTP ${response.code}）")
                val body = response.body
                val totalBytes = body.contentLength().takeIf { it > 0 } ?: rom.sizeBytes

                dest.outputStream().buffered(BUFFER_SIZE).use { out ->
                    body.byteStream().buffered(BUFFER_SIZE).use { input ->
                        var downloaded = 0L
                        val buf = ByteArray(BUFFER_SIZE)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            out.write(buf, 0, read)
                            downloaded += read
                            val progress = DownloadProgress(rom.id, downloaded, totalBytes, ROMDownloadState.DOWNLOADING)
                            updateProgress(rom.id, downloaded, totalBytes, ROMDownloadState.DOWNLOADING)
                            onProgress(progress)
                        }
                    }
                }
            }

            updateProgress(rom.id, rom.sizeBytes, rom.sizeBytes, ROMDownloadState.VERIFYING)
            if (!verifyFile(dest, rom.sha256)) {
                dest.delete()
                updateProgress(rom.id, 0L, rom.sizeBytes, ROMDownloadState.CORRUPTED)
                error("SHA-256 校验失败：${rom.id}")
            }

            updateProgress(rom.id, rom.sizeBytes, rom.sizeBytes, ROMDownloadState.READY)
            refreshROM(rom.id, dest)
            dest
        }
    }

    suspend fun delete(rom: ROMImage) = withContext(Dispatchers.IO) {
        if (rom.isLocal) {
            rom.localPath?.let { File(it).delete() }
            _localRoms.value = _localRoms.value.filterNot { it.id == rom.id }
            saveLocalRoms()
        } else {
            File(romsDir, "${rom.id}.vrom").delete()
            refreshROM(rom.id, null)
        }
    }

    // 支持三种本地镜像：.vrom（内含 manifest.json）、GSI system.img、以及含 system.img/rootfs.img 的 ROM.zip
    suspend fun importLocalRom(sourceUri: Uri): Result<ROMImage> = withContext(Dispatchers.IO) {
        runCatching {
            val id = "local-${UUID.randomUUID()}"
            val pickedName = queryDisplayName(sourceUri) ?: "local-${id.takeLast(6)}.vrom"
            val extension = pickedName.substringAfterLast('.', "vrom").lowercase()
            val destExt = when (extension) {
                "img" -> "img"
                "zip" -> "zip"
                else -> "vrom"
            }
            val dest = File(romsDir, "$id.$destExt")

            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                dest.outputStream().buffered(BUFFER_SIZE).use { output -> input.copyTo(output, BUFFER_SIZE) }
            } ?: error("无法打开所选文件")

            val rom = when {
                destExt == "vrom" -> buildVromRom(id, dest, pickedName)
                destExt == "zip" && runCatching { readVromManifest(dest) }.isSuccess ->
                    buildVromRom(id, dest, pickedName)
                destExt == "img" -> buildCustomImageRom(id, dest, pickedName, isGsi = true)
                destExt == "zip" -> buildCustomImageRom(id, dest, pickedName, isGsi = false)
                else -> error("不支持的镜像格式：.$extension")
            }

            _localRoms.value = _localRoms.value + rom
            saveLocalRoms()
            rom
        }
    }

    private fun buildVromRom(id: String, dest: File, pickedName: String): ROMImage {
        val entry = runCatching { readVromManifest(dest) }.getOrNull() ?: run {
            dest.delete()
            error("不是有效的 .vrom 文件（缺少或无法读取 manifest.json）")
        }
        return ROMImage(
            id = id,
            displayName = entry.displayName,
            androidVersion = entry.androidVersion,
            apiLevel = entry.apiLevel,
            description = "从设备存储导入的 .vrom 镜像（$pickedName）",
            downloadUrl = "",
            sha256 = hashFile(dest),
            sizeBytes = dest.length(),
            supportedAbis = entry.supportedAbis,
            has32BitSupport = entry.has32BitSupport,
            releaseDate = entry.releaseDate,
            isLocal = true,
            localPath = dest.absolutePath,
            isDownloaded = true,
            downloadState = ROMDownloadState.READY,
        )
    }

    private fun buildCustomImageRom(id: String, dest: File, pickedName: String, isGsi: Boolean): ROMImage {
        if (!isGsi) {
            val hasSystemImage = runCatching {
                ZipFile(dest).use { zip ->
                    zip.entries().asSequence().any {
                        it.name == "system.img" ||
                            it.name == "rootfs.img" ||
                            it.name.endsWith("/system.img") ||
                            it.name.endsWith("/rootfs.img")
                    }
                }
            }.getOrDefault(false)
            if (!hasSystemImage) {
                dest.delete()
                error("ROM.zip 中未找到 system.img 或 rootfs.img")
            }
        }
        val baseName = pickedName.substringBeforeLast('.')
        val version = inferAndroidVersion(baseName)
        val apiLevel = apiLevelForVersion(version)
        return ROMImage(
            id = id,
            displayName = baseName,
            androidVersion = version,
            apiLevel = apiLevel,
            description = if (isGsi) "本地导入的 GSI system.img" else "本地导入的 ROM.zip 镜像包",
            downloadUrl = "",
            sha256 = hashFile(dest),
            sizeBytes = dest.length(),
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
            has32BitSupport = true,
            releaseDate = "本地导入",
            isLocal = true,
            localPath = dest.absolutePath,
            isDownloaded = true,
            downloadState = ROMDownloadState.READY,
        )
    }

    private fun inferAndroidVersion(name: String): String {
        val match = Regex("(?i)(?:android|lineageos|lineage|pixelos|aosp)[-_ ]?(\\d{1,2})").find(name)
        val candidate = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (candidate != null && candidate in 8..17) candidate.toString() else "自定义"
    }

    private fun apiLevelForVersion(version: String): Int = when (version) {
        "10" -> 29
        "11" -> 30
        "12" -> 31
        "13" -> 33
        "14" -> 34
        "15" -> 35
        "16" -> 36
        "17" -> 37
        else -> 30
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun mergeCatalog(manifest: List<ROMImage>, local: List<ROMImage>): List<ROMImage> {
        val byId = LinkedHashMap<String, ROMImage>()
        BuiltInRomCatalog.entries.forEach { byId[it.id] = it }
        manifest.forEach { byId[it.id] = it }
        local.forEach { byId[it.id] = it }
        return byId.values.sortedWith(
            compareByDescending<ROMImage> { it.apiLevel }
                .thenByDescending { it.isLocal }
                .thenBy { it.displayName },
        )
    }

    private fun readVromManifest(vromFile: File): VromManifestEntry {
        ZipFile(vromFile).use { zip ->
            val entry = zip.getEntry("manifest.json") ?: error("压缩包中缺少 manifest.json")
            val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            return json.decodeFromString(text)
        }
    }

    private fun loadLocalRoms(): List<ROMImage> {
        if (!localRomsFile.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<ROMImage>>(localRomsFile.readText()) }.getOrDefault(emptyList())
    }

    private fun saveLocalRoms() {
        runCatching { localRomsFile.writeText(json.encodeToString(_localRoms.value)) }
    }

    fun getROMFile(romId: String): File? {
        val rom = getRom(romId)
        if (rom?.isLocal == true) {
            return rom.localPath?.let { File(it) }?.takeIf { it.exists() }
        }
        val f = File(romsDir, "$romId.vrom")
        return if (f.exists()) f else null
    }

    fun getRom(romId: String): ROMImage? = (_localRoms.value + _manifestRoms.value + BuiltInRomCatalog.entries).find { it.id == romId }

    private fun hashFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(BUFFER_SIZE).use { stream ->
            val buf = ByteArray(BUFFER_SIZE)
            var read: Int
            while (stream.read(buf).also { read = it } != -1) digest.update(buf, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun verifyFile(file: File, expectedSha256: String): Boolean {
        if (!file.exists()) return false
        return hashFile(file).equals(expectedSha256, ignoreCase = true)
    }

    private fun updateProgress(romId: String, downloaded: Long, total: Long, state: ROMDownloadState) {
        _downloadProgress.value = _downloadProgress.value + (romId to DownloadProgress(romId, downloaded, total, state))
    }

    private fun refreshROM(romId: String, localFile: File?) {
        _manifestRoms.value = _manifestRoms.value.map { rom ->
            if (rom.id == romId) {
                rom.copy(
                    localPath = localFile?.absolutePath,
                    isDownloaded = localFile != null,
                    downloadState = if (localFile != null) ROMDownloadState.READY else ROMDownloadState.NOT_DOWNLOADED,
                )
            } else {
                rom
            }
        }
    }

    @Serializable
    private data class VromManifestEntry(
        val displayName: String,
        val androidVersion: String,
        val apiLevel: Int,
        val supportedAbis: List<String>,
        val has32BitSupport: Boolean = false,
        val releaseDate: String = "",
    )

    companion object {
        private const val MANIFEST_URL = "https://vineos.hexadecinull.dpdns.org/roms/manifest.json"
        private const val BUFFER_SIZE = 64 * 1024
    }
}

package com.dsh.mobile

import android.content.Context
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/**
 * Builds one root filesystem from the official base and harness layers.
 * Persistent /root data lives beside versioned rootfs directories, so base upgrades never erase it.
 */
class OfficialRuntimeRootfsInstaller(
    context: Context,
    private val extractor: SecureRuntimeLayerExtractor = SecureRuntimeLayerExtractor()
) {
    private val runtimeRoot = File(context.filesDir, "dsh-runtime").canonicalFile

    data class InstalledRuntime(
        val releaseId: String,
        val sequence: Long,
        val abi: String,
        val versionDirectory: File,
        val rootfs: File,
        val home: File,
        val workspaces: File,
        val manifest: OfficialDshRuntimeManifest
    )

    fun install(
        downloaded: OfficialRuntimeAssetDownloader.DownloadedRelease,
        onProgress: ((layer: String, entries: Int, totalEntries: Int, bytes: Long) -> Unit)? = null
    ): InstalledRuntime {
        check(android.os.Build.VERSION.SDK_INT >= 26) {
            "The official local PRoot runtime requires Android 8.0 or newer"
        }
        val manifest = OfficialDshRuntimeManifest.verifyAndParse(
            downloaded.manifestBytes,
            downloaded.signatureBase64,
            downloaded.manifest.arch.abi,
            BuildConfig.VERSION_NAME,
            null,
            false
        )
        require(manifest == downloaded.manifest) { "Downloaded runtime manifest object does not match signed bytes" }
        val layers = manifest.arch.layers
        require(layers.size == 2 && layers[0].name == "base" && layers[1].name == "harness")
        require(downloaded.layerArchives.size == 2)
        require(downloaded.layerArchives.all { it.isFile })

        if (!runtimeRoot.exists() && !runtimeRoot.mkdirs()) throw IOException("Cannot create DSH runtime directory")
        val versions = File(runtimeRoot, "versions")
        val stagingRoot = File(runtimeRoot, "staging")
        if (!versions.exists() && !versions.mkdirs()) throw IOException("Cannot create runtime versions directory")
        if (!stagingRoot.exists() && !stagingRoot.mkdirs()) throw IOException("Cannot create runtime staging directory")
        require(stagingRoot.canonicalFile.parentFile == runtimeRoot) {
            "Runtime staging directory escaped the private runtime root"
        }
        require(isDirectoryWithoutFollowingLinks(stagingRoot)) {
            "Runtime staging path must be a real directory, not a symbolic link"
        }
        cleanupOrphanedStaging(stagingRoot)

        val versionName = manifest.releaseId + "-" + manifest.arch.abi
        require(versionName.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$")))
        val destination = File(versions, versionName)
        if (lstatOrNull(destination) != null) {
            val existing = safeVersionDirectory(versionName)
            val existingInfo = existing?.let(::readRuntimeInfo)
            val existingManifest = if (existing != null && existingInfo != null) {
                loadVerifiedManifest(existing, existingInfo)
            } else null
            if (existing != null && existingInfo != null && existingManifest == manifest &&
                File(existing, "rootfs").isDirectory) {
                val home = File(runtimeRoot, "home")
                val workspaces = File(runtimeRoot, "workspaces")
                if (!home.exists() && !home.mkdirs()) throw IOException("Cannot create persistent DSH home")
                if (!workspaces.exists() && !workspaces.mkdirs()) throw IOException("Cannot create persistent workspaces")
                Os.chmod(home.absolutePath, 0x1c0)
                Os.chmod(workspaces.absolutePath, 0x1c0)
                val pointer = readPointer()
                writePointer(active = versionName, previous = pointer.first?.takeIf { it != versionName } ?: pointer.second)
                return InstalledRuntime(
                    manifest.releaseId, manifest.sequence, manifest.arch.abi,
                    existing, File(existing, "rootfs"), home, workspaces, manifest
                )
            }
            throw IOException("A conflicting or incomplete directory already uses this Runtime release ID")
        }
        val totalExpanded = layers.sumOf { it.unpackedSize }
        val required = totalExpanded + totalExpanded * 3 / 10 + HEADROOM_BYTES
        val available = StatFs(runtimeRoot.absolutePath).availableBytes
        if (available < required) {
            throw IOException("Not enough free space for DSH runtime: need $required bytes, have $available")
        }

        val staging = File(stagingRoot, ".$versionName-${UUID.randomUUID()}")
        if (!staging.mkdir()) throw IOException("Cannot create DSH rootfs staging directory")
        val rootfs = File(staging, "rootfs")
        if (!rootfs.mkdir()) throw IOException("Cannot create rootfs staging directory")

        var published = false
        try {
            writeSynced(File(staging, MANIFEST_FILE), downloaded.manifestBytes)
            writeSynced(File(staging, SIGNATURE_FILE), downloaded.signatureBase64.toByteArray(Charsets.US_ASCII))
            val directoryModes = LinkedHashMap<String, Int>()
            for (index in layers.indices) {
                val layer = layers[index]
                val archive = downloaded.layerArchives[index]
                verifyLayerArchive(archive, layer.asset)
                val result = extractor.extractIntoRoot(archive, rootfs, layer)
                directoryModes.putAll(result.directoryModes)
                onProgress?.invoke(layer.name, result.entries, layer.entries, result.unpackedBytes)
            }
            extractor.applyDirectoryModes(rootfs, directoryModes)

            // These are the documented guest entrypoints required by PRoot's clean env -i.
            require(pathExistsWithoutFollowingOutside(rootfs, "/usr/bin/env")) {
                "Official rootfs is missing /usr/bin/env"
            }
            require(pathExistsWithoutFollowingOutside(rootfs, "/bin/bash")) {
                "Official rootfs is missing /bin/bash"
            }
            require(pathExistsWithoutFollowingOutside(rootfs, manifest.entrypoint)) {
                "Official rootfs is missing ${manifest.entrypoint}"
            }

            writeSynced(
                File(staging, RUNTIME_INFO),
                manifest.releaseId + "\n" + manifest.sequence + "\n" + manifest.arch.abi + "\n"
            )
            Os.rename(staging.absolutePath, destination.absolutePath)
            published = true

            val home = File(runtimeRoot, "home")
            val workspaces = File(runtimeRoot, "workspaces")
            if (!home.exists() && !home.mkdirs()) throw IOException("Cannot create persistent DSH home")
            if (!workspaces.exists() && !workspaces.mkdirs()) throw IOException("Cannot create persistent workspaces")
            Os.chmod(home.absolutePath, 0x1c0) // 0700
            Os.chmod(workspaces.absolutePath, 0x1c0)

            val pointer = readPointer()
            writePointer(active = versionName, previous = pointer.first ?: pointer.second)
            return InstalledRuntime(
                manifest.releaseId, manifest.sequence, manifest.arch.abi,
                destination, File(destination, "rootfs"), home, workspaces, manifest
            )
        } catch (failure: Throwable) {
            if (published) deleteTreeWithoutFollowingLinks(destination)
            throw failure
        } finally {
            if (!published) deleteTreeWithoutFollowingLinks(staging)
        }
    }

    fun installedSequence(): Long? = active()?.sequence

    fun active(): InstalledRuntime? {
        val (active, _) = readPointer()
        val name = active ?: return null
        val dir = safeVersionDirectory(name) ?: return null
        val info = readRuntimeInfo(dir) ?: return null
        val manifest = loadVerifiedManifest(dir, info) ?: return null
        val rootfs = File(dir, "rootfs")
        if (!rootfs.isDirectory) return null
        return InstalledRuntime(
            info.first, info.second, info.third, dir, rootfs,
            File(runtimeRoot, "home"), File(runtimeRoot, "workspaces"), manifest
        )
    }

    /** Explicit user rollback only; automatic updates never change this pointer backwards. */
    fun rollback(): InstalledRuntime {
        val (active, previous) = readPointer()
        val prior = previous ?: throw IllegalStateException("No previous DSH runtime is available")
        val dir = safeVersionDirectory(prior) ?: throw IOException("Previous DSH runtime is missing")
        val info = readRuntimeInfo(dir) ?: throw IOException("Previous DSH runtime metadata is missing")
        val manifest = loadVerifiedManifest(dir, info) ?: throw IOException("Previous DSH runtime manifest failed verification")
        val rootfs = File(dir, "rootfs")
        require(rootfs.isDirectory) { "Previous DSH rootfs is missing" }
        writePointer(active = prior, previous = active)
        return InstalledRuntime(
            info.first, info.second, info.third, dir, rootfs,
            File(runtimeRoot, "home"), File(runtimeRoot, "workspaces"), manifest
        )
    }

    private fun loadVerifiedManifest(
        directory: File,
        info: Triple<String, Long, String>
    ): OfficialDshRuntimeManifest? = runCatching {
        val bytes = File(directory, MANIFEST_FILE).readBytes()
        val signature = File(directory, SIGNATURE_FILE).readText(Charsets.US_ASCII).trim()
        OfficialDshRuntimeManifest.verifyAndParse(
            bytes, signature, info.third, BuildConfig.VERSION_NAME, info.second, false
        ).also { manifest ->
            require(manifest.releaseId == info.first && manifest.sequence == info.second)
        }
    }.getOrNull()

    private fun readRuntimeInfo(directory: File): Triple<String, Long, String>? {
        val file = File(directory, RUNTIME_INFO)
        if (!file.isFile) return null
        val lines = file.readLines(Charsets.UTF_8)
        if (lines.size != 3) return null
        val releaseId = lines[0]
        val sequence = lines[1].toLongOrNull() ?: return null
        val abi = lines[2]
        if (!releaseId.matches(Regex("^[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}-[0-9]{1,3}$")) ||
            sequence <= 0 || abi !in setOf("arm64-v8a", "x86_64")) return null
        return Triple(releaseId, sequence, abi)
    }

    private fun verifyLayerArchive(file: File, asset: OfficialDshRuntimeManifest.FileAsset) {
        require(file.isFile && file.name == asset.file && file.length() == asset.size) {
            "Runtime layer archive size or name does not match the signed manifest"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        require(actual == asset.sha256) { "Runtime layer SHA-256 changed after download" }
    }

    private fun pathExistsWithoutFollowingOutside(rootfs: File, guestPath: String): Boolean {
        if (!guestPath.startsWith("/") || guestPath.split('/').any { it == ".." }) return false
        val path = File(rootfs, guestPath.removePrefix("/"))
        return try {
            Os.lstat(path.absolutePath)
            true
        } catch (e: ErrnoException) {
            if (e.errno == android.system.OsConstants.ENOENT) false else throw IOException("Cannot inspect guest path", e)
        }
    }

    private fun safeVersionDirectory(name: String): File? {
        if (!name.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$"))) return null
        val versions = File(runtimeRoot, "versions").canonicalFile
        val dir = File(versions, name).canonicalFile
        return dir.takeIf { it.path.startsWith(versions.path + File.separator) && it.isDirectory }
    }

    private fun readPointer(): Pair<String?, String?> {
        val file = File(runtimeRoot, POINTER_FILE)
        if (!file.isFile) return null to null
        val lines = file.readLines(Charsets.UTF_8)
        if (lines.size != 2) throw IOException("DSH runtime activation pointer is malformed")
        val active = lines[0].takeIf { it.isNotBlank() }
        val previous = lines[1].takeIf { it.isNotBlank() }
        listOfNotNull(active, previous).forEach {
            if (!it.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$"))) {
                throw IOException("DSH runtime activation pointer contains an invalid version")
            }
        }
        return active to previous
    }

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file, false).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }

    private fun writeSynced(file: File, value: String) {
        FileOutputStream(file, false).use { output ->
            output.write(value.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }

    private fun writePointer(active: String, previous: String?) {
        require(active.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$")))
        require(previous == null || previous.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$")))
        val target = File(runtimeRoot, POINTER_FILE)
        val temporary = File(runtimeRoot, POINTER_FILE + ".tmp")
        FileOutputStream(temporary, false).use { output ->
            output.write((active + "\n" + (previous ?: "") + "\n").toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        Os.rename(temporary.absolutePath, target.absolutePath)
    }

    private fun lstatOrNull(file: File): android.system.StructStat? =
        try { Os.lstat(file.absolutePath) } catch (e: ErrnoException) {
            if (e.errno == android.system.OsConstants.ENOENT) null else throw IOException("Cannot inspect runtime path", e)
        }

    /**
     * Removes abandoned extraction directories left by a process killed during installation.
     * Fresh staging trees are retained to avoid racing a concurrently running installer.
     * Deletion uses lstat at every level and never follows symbolic links.
     */
    private fun cleanupOrphanedStaging(stagingRoot: File, nowMillis: Long = System.currentTimeMillis()) {
        val entries = stagingRoot.listFiles() ?: return
        entries.forEach { candidate ->
            if (!candidate.name.matches(Regex("^\\\\..+-[0-9a-fA-F-]{36}$"))) return@forEach
            val ageMillis = nowMillis - candidate.lastModified()
            if (ageMillis < ORPHAN_STAGING_MAX_AGE_MILLIS) return@forEach
            val stat = lstatOrNull(candidate) ?: return@forEach
            if ((stat.st_mode and android.system.OsConstants.S_IFMT) != android.system.OsConstants.S_IFDIR) {
                return@forEach
            }
            deleteTreeWithoutFollowingLinks(candidate)
        }
    }

    private fun isDirectoryWithoutFollowingLinks(file: File): Boolean {
        val stat = lstatOrNull(file) ?: return false
        return (stat.st_mode and android.system.OsConstants.S_IFMT) == android.system.OsConstants.S_IFDIR
    }

    private fun deleteTreeWithoutFollowingLinks(file: File) {
        val stat = try { Os.lstat(file.absolutePath) } catch (_: Exception) { null } ?: return
        if ((stat.st_mode and android.system.OsConstants.S_IFMT) == android.system.OsConstants.S_IFDIR) {
            file.listFiles()?.forEach { deleteTreeWithoutFollowingLinks(it) }
            runCatching { Os.remove(file.absolutePath) }
        } else {
            runCatching { Os.remove(file.absolutePath) }
        }
    }

    companion object {
        private const val POINTER_FILE = "official-runtime-state"
        private const val RUNTIME_INFO = "runtime-info"
        private const val MANIFEST_FILE = "manifest.json"
        private const val SIGNATURE_FILE = "manifest.json.sig"
        private const val HEADROOM_BYTES = 128L * 1024 * 1024
        private const val ORPHAN_STAGING_MAX_AGE_MILLIS = 24L * 60 * 60 * 1000
    }
}

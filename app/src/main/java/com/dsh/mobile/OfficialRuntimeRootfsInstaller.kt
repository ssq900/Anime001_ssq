package com.dsh.mobile

import android.content.Context
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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
        val workspaces: File
    )

    fun install(
        downloaded: OfficialRuntimeAssetDownloader.DownloadedRelease,
        onProgress: ((layer: String, entries: Int, totalEntries: Int, bytes: Long) -> Unit)? = null
    ): InstalledRuntime {
        check(android.os.Build.VERSION.SDK_INT >= 26) {
            "The official local PRoot runtime requires Android 8.0 or newer"
        }
        val manifest = downloaded.manifest
        val layers = manifest.arch.layers
        require(layers.size == 2 && layers[0].name == "base" && layers[1].name == "harness")
        require(downloaded.layerArchives.size == 2)
        require(downloaded.layerArchives.all { it.isFile })

        if (!runtimeRoot.exists() && !runtimeRoot.mkdirs()) throw IOException("Cannot create DSH runtime directory")
        val versions = File(runtimeRoot, "versions")
        val stagingRoot = File(runtimeRoot, "staging")
        if (!versions.exists() && !versions.mkdirs()) throw IOException("Cannot create runtime versions directory")
        if (!stagingRoot.exists() && !stagingRoot.mkdirs()) throw IOException("Cannot create runtime staging directory")

        val totalExpanded = layers.sumOf { it.unpackedSize }
        val required = totalExpanded + totalExpanded * 3 / 10 + HEADROOM_BYTES
        val available = StatFs(runtimeRoot.absolutePath).availableBytes
        if (available < required) {
            throw IOException("Not enough free space for DSH runtime: need $required bytes, have $available")
        }

        val versionName = manifest.releaseId + "-" + manifest.arch.abi
        require(versionName.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$")))
        val destination = File(versions, versionName)
        if (lstatOrNull(destination) != null) {
            throw IOException("This official DSH runtime release is already installed")
        }
        val staging = File(stagingRoot, ".$versionName-${UUID.randomUUID()}")
        if (!staging.mkdir()) throw IOException("Cannot create DSH rootfs staging directory")
        val rootfs = File(staging, "rootfs")
        if (!rootfs.mkdir()) throw IOException("Cannot create rootfs staging directory")

        var published = false
        try {
            val directoryModes = LinkedHashMap<String, Int>()
            for (index in layers.indices) {
                val layer = layers[index]
                val archive = downloaded.layerArchives[index]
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
                destination, File(destination, "rootfs"), home, workspaces
            )
        } catch (failure: Throwable) {
            if (published) deleteTreeWithoutFollowingLinks(destination)
            throw failure
        } finally {
            if (!published) deleteTreeWithoutFollowingLinks(staging)
        }
    }

    fun active(): InstalledRuntime? {
        val (active, _) = readPointer()
        val name = active ?: return null
        val dir = safeVersionDirectory(name) ?: return null
        val rootfs = File(dir, "rootfs")
        if (!rootfs.isDirectory) return null
        val home = File(runtimeRoot, "home")
        val workspaces = File(runtimeRoot, "workspaces")
        return InstalledRuntime(name.substringBeforeLast('-'), 0L, name.substringAfterLast('-'), dir, rootfs, home, workspaces)
    }

    /** Explicit user rollback only; automatic updates never change this pointer backwards. */
    fun rollback(): InstalledRuntime {
        val (active, previous) = readPointer()
        val prior = previous ?: throw IllegalStateException("No previous DSH runtime is available")
        val dir = safeVersionDirectory(prior) ?: throw IOException("Previous DSH runtime is missing")
        writePointer(active = prior, previous = active)
        val rootfs = File(dir, "rootfs")
        require(rootfs.isDirectory) { "Previous DSH rootfs is missing" }
        return InstalledRuntime(
            prior.substringBeforeLast('-'), 0L, prior.substringAfterLast('-'),
            dir, rootfs, File(runtimeRoot, "home"), File(runtimeRoot, "workspaces")
        )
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

    private fun deleteTreeWithoutFollowingLinks(file: File) {
        val stat = try { Os.lstat(file.absolutePath) } catch (_: Exception) { null } ?: return
        if ((stat.st_mode and android.system.OsConstants.S_IFMT) == android.system.OsConstants.S_IFDIR) {
            file.listFiles()?.forEach { deleteTreeWithoutFollowingLinks(it) }
            runCatching { Os.rmdir(file.absolutePath) }
        } else {
            runCatching { Os.unlink(file.absolutePath) }
        }
    }

    companion object {
        private const val POINTER_FILE = "official-runtime-state"
        private const val HEADROOM_BYTES = 128L * 1024 * 1024
    }
}

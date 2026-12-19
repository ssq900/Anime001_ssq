package com.dsh.mobile

import android.system.Os
import android.system.OsConstants
import com.github.luben.zstd.ZstdInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Bounded GNU-tar/Zstandard extraction for signed official runtime layers.
 * Archive-created symlinks are deferred until all regular files are written.
 */
class SecureRuntimeLayerExtractor {
    data class Result(
        val directory: File,
        val entries: Int,
        val unpackedBytes: Long,
        val directoryModes: Map<String, Int>
    )

    fun installAtomically(
        archive: File,
        destination: File,
        layer: OfficialDshRuntimeManifest.Layer
    ): Result {
        require(archive.isFile) { "Runtime layer archive is missing" }
        val target = destination.absoluteFile
        val parent = target.parentFile ?: throw IOException("Runtime install destination has no parent")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Cannot create runtime install parent")
        if (lstatOrNull(target) != null) throw IOException("Runtime layer destination already exists")
        val staging = File(parent, ".${target.name}.staging-${java.util.UUID.randomUUID()}")
        if (!staging.mkdir()) throw IOException("Cannot create isolated runtime staging directory")
        try {
            val result = extractInto(archive, staging, layer, mergeDirectories = false)
            applyDirectoryModes(staging, result.directoryModes)
            if (lstatOrNull(target) != null) throw IOException("Runtime destination appeared during installation")
            Os.rename(staging.absolutePath, target.absolutePath)
            return result.copy(directory = target)
        } catch (failure: Throwable) {
            deleteTreeWithoutFollowingLinks(staging)
            throw failure
        }
    }

    /**
     * Extract into an existing private staging root. Used to apply the harness layer on top of base.
     * Existing directories may be shared; files/symlinks may not be overwritten implicitly.
     * Directory modes are returned so callers can apply them only after every layer is unpacked.
     */
    fun extractIntoRoot(
        archive: File,
        rootDirectory: File,
        layer: OfficialDshRuntimeManifest.Layer
    ): Result {
        require(archive.isFile) { "Runtime layer archive is missing" }
        require(rootDirectory.isDirectory) { "Runtime staging root is missing" }
        return extractInto(archive, rootDirectory, layer, mergeDirectories = true)
    }

    fun applyDirectoryModes(rootDirectory: File, modes: Map<String, Int>) {
        val root = rootDirectory.canonicalFile
        modes.entries.sortedByDescending { it.key.count { ch -> ch == '/' } }.forEach { (relative, mode) ->
            val directory = File(root, relative)
            ensureNoSymlinkParents(root, directory.parentFile)
            val stat = lstatOrNull(directory) ?: throw IOException("Runtime directory disappeared: $relative")
            if ((stat.st_mode and OsConstants.S_IFMT) != OsConstants.S_IFDIR) {
                throw IOException("Runtime directory changed type: $relative")
            }
            Os.chmod(directory.absolutePath, mode)
        }
    }

    private fun extractInto(
        archive: File,
        destinationRoot: File,
        layer: OfficialDshRuntimeManifest.Layer,
        mergeDirectories: Boolean
    ): Result {
        val root = destinationRoot.canonicalFile
        val seen = HashSet<String>()
        val directoryModes = LinkedHashMap<String, Int>()
        val links = ArrayList<Pair<String, String>>()
        var entryCount = 0
        var unpackedBytes = 0L

        archive.inputStream().buffered().use { fileInput ->
            ZstdInputStream(fileInput).setLongMax(layer.zstdWindowLog).use { zstd ->
                TarArchiveInputStream(zstd).use { tar ->
                    while (true) {
                        val entry = tar.nextTarEntry ?: break
                        entryCount++
                        if (entryCount > layer.entries) throw IOException("Runtime layer has too many entries")
                        val relative = validateArchivePath(entry.name, entry.isDirectory)
                        validateOwnership(relative, entry.isDirectory, layer)
                        if (!seen.add(relative)) throw IOException("Duplicate runtime archive entry: $relative")
                        val output = File(root, relative)
                        ensureNoSymlinkParents(root, output.parentFile)
                        ensureInsideRoot(root, output)

                        when {
                            entry.isDirectory -> {
                                val stat = lstatOrNull(output)
                                if (stat == null) {
                                    if (!output.mkdir() && !output.isDirectory) {
                                        throw IOException("Cannot create runtime directory: $relative")
                                    }
                                } else if ((stat.st_mode and OsConstants.S_IFMT) != OsConstants.S_IFDIR || !mergeDirectories) {
                                    throw IOException("Runtime directory collides with an existing entry: $relative")
                                }
                                directoryModes[relative] = safeMode(entry.mode, directory = true)
                            }
                            entry.isFile -> {
                                val parent = output.parentFile
                                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                                    throw IOException("Cannot create runtime file parent")
                                }
                                if (lstatOrNull(output) != null) {
                                    throw IOException("Runtime file path already exists: $relative")
                                }
                                val size = entry.size
                                if (size < 0 || size > layer.unpackedSize || unpackedBytes > layer.unpackedSize - size) {
                                    throw IOException("Runtime layer exceeds signed expanded-size limit")
                                }
                                FileOutputStream(output, false).use { sink ->
                                    val buffer = ByteArray(64 * 1024)
                                    var copied = 0L
                                    while (copied < size) {
                                        val count = tar.read(buffer, 0, minOf(buffer.size.toLong(), size - copied).toInt())
                                        if (count < 0) throw IOException("Truncated runtime tar entry")
                                        sink.write(buffer, 0, count)
                                        copied += count
                                    }
                                    sink.fd.sync()
                                }
                                unpackedBytes += size
                                Os.chmod(output.absolutePath, safeMode(entry.mode, directory = false))
                            }
                            entry.isSymbolicLink -> {
                                if (lstatOrNull(output) != null) {
                                    throw IOException("Runtime symlink path already exists: $relative")
                                }
                                validateSymlinkTarget(relative, entry.linkName)
                                links.add(relative to entry.linkName)
                            }
                            else -> throw IOException("Unsupported special file in runtime layer: $relative")
                        }
                    }
                }
            }
        }

        if (entryCount != layer.entries) throw IOException("Runtime layer entry count does not match signed manifest")
        if (unpackedBytes != layer.unpackedSize) throw IOException("Runtime layer expanded size does not match signed manifest")

        for ((relative, target) in links) {
            val link = File(root, relative)
            ensureNoSymlinkParents(root, link.parentFile)
            if (lstatOrNull(link) != null) throw IOException("Runtime symlink path collides with an existing entry")
            Os.symlink(target, link.absolutePath)
        }
        return Result(root, entryCount, unpackedBytes, directoryModes)
    }

    internal fun validateArchivePath(raw: String, directory: Boolean): String {
        val normalized = if (directory && raw.endsWith("/")) raw.dropLast(1) else raw
        if (normalized.isEmpty() || normalized.startsWith("/") || normalized.startsWith("./") ||
            normalized.contains('\\\\') || normalized.contains('\\u0000') || normalized.endsWith("/")) {
            throw IOException("Unsafe runtime archive path")
        }
        val parts = normalized.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) {
            throw IOException("Runtime archive path traversal rejected")
        }
        return parts.joinToString(File.separator)
    }

    private fun validateOwnership(relative: String, directory: Boolean, layer: OfficialDshRuntimeManifest.Layer) {
        val guest = "/" + relative.replace(File.separatorChar, '/')
        val excluded = layer.excludes.any { guest == it || guest.startsWith(it.trimEnd('/') + "/") }
        if (excluded) throw IOException("Runtime layer writes into an excluded path: $guest")
        val owned = layer.owns.any { path ->
            path == "/" || guest == path || guest.startsWith(path.trimEnd('/') + "/") ||
                (directory && path.startsWith(guest.trimEnd('/') + "/"))
        }
        if (!owned) throw IOException("Runtime layer writes outside its declared ownership: $guest")
    }

    internal fun validateSymlinkTarget(linkPath: String, rawTarget: String) {
        if (rawTarget.isEmpty() || rawTarget.contains('\\u0000') || rawTarget.contains('\\\\')) {
            throw IOException("Invalid runtime symlink target")
        }
        val stack = ArrayList<String>()
        if (!rawTarget.startsWith("/")) {
            val parent = linkPath.substringBeforeLast('/', "")
            if (parent.isNotEmpty()) stack.addAll(parent.split('/'))
        }
        for (part in rawTarget.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isEmpty()) throw IOException("Runtime symlink escapes root filesystem")
                    else stack.removeAt(stack.lastIndex)
                else -> stack.add(part)
            }
        }
    }

    private fun ensureInsideRoot(root: File, candidate: File) {
        val canonical = candidate.canonicalFile
        if (canonical.path != root.path && !canonical.path.startsWith(root.path + File.separator)) {
            throw IOException("Runtime archive entry escapes staging directory")
        }
    }

    private fun ensureNoSymlinkParents(root: File, parent: File?) {
        if (parent == null) return
        ensureInsideRoot(root, parent)
        var cursor: File? = parent
        while (cursor != null && cursor.path.startsWith(root.path)) {
            val stat = lstatOrNull(cursor)
            if (stat != null && (stat.st_mode and OsConstants.S_IFMT) != OsConstants.S_IFDIR) {
                throw IOException("Runtime parent is not a real directory")
            }
            cursor = cursor.parentFile
        }
    }

    private fun safeMode(mode: Int, directory: Boolean): Int {
        val permissions = mode and 0x1ff
        return if (directory) permissions or 0x100 else permissions
    }

    private fun lstatOrNull(file: File): android.system.StructStat? =
        try { Os.lstat(file.absolutePath) } catch (e: android.system.ErrnoException) {
            if (e.errno == OsConstants.ENOENT) null else throw IOException("Cannot inspect runtime path", e)
        }

    private fun deleteTreeWithoutFollowingLinks(file: File) {
        val stat = try { Os.lstat(file.absolutePath) } catch (_: Exception) { null } ?: return
        if ((stat.st_mode and OsConstants.S_IFMT) == OsConstants.S_IFDIR) {
            file.listFiles()?.forEach { deleteTreeWithoutFollowingLinks(it) }
        }
        runCatching { Os.unlink(file.absolutePath) }.recoverCatching { Os.rmdir(file.absolutePath) }
    }
}

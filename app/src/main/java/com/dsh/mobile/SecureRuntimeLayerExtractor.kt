package com.dsh.mobile

import android.system.Os
import android.system.OsConstants
import com.github.luben.zstd.ZstdInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Extracts one signed GNU-tar/Zstandard layer into an isolated staging directory and publishes
 * it with a same-filesystem rename. It never follows archive-created symlinks while writing.
 */
class SecureRuntimeLayerExtractor {
    data class Result(val directory: File, val entries: Int, val unpackedBytes: Long)

    fun installAtomically(
        archive: File,
        destination: File,
        layer: OfficialDshRuntimeManifest.Layer
    ): Result {
        require(archive.isFile) { "Runtime layer archive is missing" }
        val target = destination.absoluteFile
        val parent = target.parentFile ?: throw IOException("Runtime install destination has no parent")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Cannot create runtime install parent")
        require(!target.exists()) { "Runtime layer is already installed; use a new versioned destination" }

        val staging = File(parent, ".${target.name}.staging-${UUID.randomUUID()}")
        if (!staging.mkdir()) throw IOException("Cannot create isolated runtime staging directory")
        try {
            val result = extractInto(archive, staging, layer)
            if (target.exists()) throw IOException("Runtime destination appeared during installation")
            if (!staging.renameTo(target)) throw IOException("Atomic runtime layer publish failed")
            return result.copy(directory = target)
        } catch (failure: Throwable) {
            deleteTreeWithoutFollowingLinks(staging)
            throw failure
        }
    }

    private fun extractInto(
        archive: File,
        staging: File,
        layer: OfficialDshRuntimeManifest.Layer
    ): Result {
        val root = staging.canonicalFile
        val seen = HashSet<String>()
        val directories = ArrayList<Pair<File, Int>>()
        val links = ArrayList<Pair<File, String>>()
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
                        if (!seen.add(relative)) throw IOException("Duplicate runtime archive entry: $relative")
                        val output = File(root, relative)
                        ensureInsideRoot(root, output)

                        when {
                            entry.isDirectory -> {
                                ensureSafeParents(root, output.parentFile)
                                if (output.exists() && !output.isDirectory) {
                                    throw IOException("Runtime directory collides with a file")
                                }
                                if (!output.exists() && !output.mkdirs()) {
                                    throw IOException("Cannot create runtime directory: $relative")
                                }
                                directories.add(output to safeMode(entry.mode, directory = true))
                            }
                            entry.isFile -> {
                                ensureSafeParents(root, output.parentFile)
                                val parent = output.parentFile
                                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                                    throw IOException("Cannot create runtime file parent")
                                }
                                if (output.exists()) throw IOException("Runtime file path already exists")
                                val size = entry.size
                                if (size < 0 || unpackedBytes > layer.unpackedSize - size) {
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
                                }
                                unpackedBytes += size
                                Os.chmod(output.absolutePath, safeMode(entry.mode, directory = false))
                            }
                            entry.isSymbolicLink -> {
                                ensureSafeParents(root, output.parentFile)
                                validateSymlinkTarget(relative, entry.linkName)
                                links.add(output to entry.linkName)
                            }
                            else -> throw IOException("Unsupported special file in runtime layer: $relative")
                        }
                    }
                }
            }
        }

        if (entryCount != layer.entries) {
            throw IOException("Runtime layer entry count does not match signed manifest")
        }
        if (unpackedBytes != layer.unpackedSize) {
            throw IOException("Runtime layer expanded size does not match signed manifest")
        }

        // Symlinks are created only after all regular files and directories are complete.
        // No archive path is ever written through a symlink created by the archive.
        for ((link, target) in links) {
            if (link.exists()) throw IOException("Runtime symlink path collides with an existing entry")
            Os.symlink(target, link.absolutePath)
        }
        for ((directory, mode) in directories.asReversed()) {
            Os.chmod(directory.absolutePath, mode)
        }
        return Result(staging, entryCount, unpackedBytes)
    }

    internal fun validateArchivePath(raw: String, directory: Boolean): String {
        val normalized = if (directory && raw.endsWith("/")) raw.dropLast(1) else raw
        if (normalized.isEmpty() || normalized.startsWith("/") || normalized.startsWith("./") ||
            normalized.contains('\\') || normalized.contains('\u0000') || normalized.endsWith("/")) {
            throw IOException("Unsafe runtime archive path")
        }
        val parts = normalized.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) {
            throw IOException("Runtime archive path traversal rejected")
        }
        return parts.joinToString(File.separator)
    }

    internal fun validateSymlinkTarget(linkPath: String, rawTarget: String) {
        if (rawTarget.isEmpty() || rawTarget.contains('\u0000') || rawTarget.contains('\\')) {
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
                ".." -> if (stack.isEmpty()) {
                    throw IOException("Runtime symlink escapes root filesystem")
                } else stack.removeAt(stack.lastIndex)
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

    private fun ensureSafeParents(root: File, parent: File?) {
        if (parent == null) return
        ensureInsideRoot(root, parent)
        var cursor: File? = parent
        while (cursor != null && cursor.path.startsWith(root.path)) {
            if (cursor.exists() && !cursor.isDirectory) throw IOException("Runtime parent is not a directory")
            cursor = cursor.parentFile
        }
    }

    private fun safeMode(mode: Int, directory: Boolean): Int {
        val permissions = mode and 0x1ff
        return if (directory) permissions or 0x100 else permissions
    }

    private fun deleteTreeWithoutFollowingLinks(file: File) {
        if (!file.exists()) return
        val stat = try { Os.lstat(file.absolutePath) } catch (_: Exception) { null }
        if (stat != null && (stat.st_mode and OsConstants.S_IFMT) == OsConstants.S_IFDIR) {
            file.listFiles()?.forEach { deleteTreeWithoutFollowingLinks(it) }
        }
        file.delete()
    }
}

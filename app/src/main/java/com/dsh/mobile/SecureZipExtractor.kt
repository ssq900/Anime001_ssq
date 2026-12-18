package com.dsh.mobile

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Extracts an already-authenticated ZIP bundle into a new, private staging directory.
 *
 * The caller must verify the archive digest/signature before invoking this class and must
 * atomically activate the resulting directory only after validating its expected layout.
 * ZIP metadata never controls executable permissions; files are created as ordinary app-owned
 * files. PRoot is not a security sandbox.
 */
class SecureZipExtractor(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxExpandedBytes: Long = DEFAULT_MAX_EXPANDED_BYTES,
    private val bufferSize: Int = DEFAULT_BUFFER_SIZE
) {
    data class Result(val entries: Int, val expandedBytes: Long)

    init {
        require(maxEntries in 1..100_000)
        require(maxExpandedBytes in 1..(16L * 1024 * 1024 * 1024))
        require(bufferSize in 1024..1024 * 1024)
    }

    @Throws(Exception::class)
    fun extract(archive: File, destination: File): Result {
        require(archive.isFile && archive.canRead()) { "Archive is not readable" }
        require(!destination.exists()) { "Destination must not already exist" }
        val parent = destination.absoluteFile.parentFile
            ?: throw IllegalArgumentException("Destination must have a parent")
        require(parent.isDirectory || parent.mkdirs()) { "Cannot create staging parent" }

        val root = destination.canonicalFile
        require(root.mkdirs()) { "Cannot create staging directory" }
        var count = 0
        var total = 0L
        val seen = HashSet<String>()

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    count++
                    require(count <= maxEntries) { "Archive contains too many entries" }
                    val relative = validateEntryName(entry.name)
                    val normalized = relative.trimEnd('/')
                    require(seen.add(normalized)) { "Duplicate archive entry" }

                    val output = File(root, normalized)
                    val canonical = output.canonicalFile
                    require(canonical.path.startsWith(root.path + File.separator)) {
                        "Archive entry escapes staging directory"
                    }

                    if (entry.isDirectory) {
                        require(!output.exists() || output.isDirectory) { "File/directory collision" }
                        require(output.isDirectory || output.mkdirs()) { "Cannot create directory" }
                    } else {
                        val outputParent = output.parentFile
                            ?: throw IllegalArgumentException("Invalid archive entry parent")
                        require(outputParent.isDirectory || outputParent.mkdirs()) {
                            "Cannot create entry directory"
                        }
                        require(!output.exists()) { "Archive entry would overwrite a file" }
                        FileOutputStream(output, false).use { fileOut ->
                            BufferedOutputStream(fileOut).use { bufferedOut ->
                                val buffer = ByteArray(bufferSize)
                                while (true) {
                                    val read = zip.read(buffer)
                                    if (read < 0) break
                                    total += read.toLong()
                                    require(total <= maxExpandedBytes) {
                                        "Archive expanded size exceeds limit"
                                    }
                                    bufferedOut.write(buffer, 0, read)
                                }
                                bufferedOut.flush()
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
            return Result(count, total)
        } catch (failure: Exception) {
            deleteRecursively(root)
            throw failure
        }
    }

    private fun validateEntryName(name: String): String {
        require(name.isNotBlank() && !name.contains('\u0000')) { "Invalid archive entry name" }
        require(!name.startsWith("/") && !name.startsWith("\\\\")) {
            "Absolute archive paths are forbidden"
        }
        require(!name.contains('\\')) { "Backslash paths are forbidden" }
        require(!Regex("^[A-Za-z]:").containsMatchIn(name)) { "Drive-qualified paths are forbidden" }
        val isDirectory = name.endsWith("/")
        val path = if (isDirectory) name.dropLast(1) else name
        val parts = path.split('/')
        require(parts.none { it.isEmpty() || it == "." || it == ".." }) {
            "Archive path traversal is forbidden"
        }
        val normalized = parts.joinToString("/")
        return if (isDirectory) "$normalized/" else normalized
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        file.delete()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 20_000
        const val DEFAULT_MAX_EXPANDED_BYTES = 4L * 1024 * 1024 * 1024
        const val DEFAULT_BUFFER_SIZE = 32 * 1024
    }
}

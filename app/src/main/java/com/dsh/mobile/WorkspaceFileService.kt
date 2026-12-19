package com.dsh.mobile

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

data class WorkspaceEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

/** Path-confined workspace file access with bounded reads and conflict-aware atomic writes. */
class WorkspaceFileService(workspace: File) {
    private val root = workspace.canonicalFile

    init { require(root.isDirectory && root.canRead()) { "Workspace is unavailable" } }

    fun list(relativeDirectory: String = ""): List<WorkspaceEntry> {
        val directory = resolve(relativeDirectory)
        require(directory.isDirectory && directory.canRead()) { "Directory is not readable" }
        return (directory.listFiles() ?: emptyArray())
            .filter { it.canonicalFile.path == it.absoluteFile.path && isInsideWorkspace(it) }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .map { file ->
                WorkspaceEntry(
                    name = file.name,
                    relativePath = root.toPath().relativize(file.canonicalFile.toPath()).toString(),
                    isDirectory = file.isDirectory,
                    sizeBytes = if (file.isFile) file.length() else 0L
                )
            }
    }

    fun read(relativePath: String, maxBytes: Long = MAX_READ_BYTES): String {
        require(maxBytes in 1..MAX_READ_BYTES)
        val file = resolve(relativePath)
        require(file.isFile && file.canRead()) { "File is not readable" }
        // Do not trust the pre-open length: another process may grow the file
        // after metadata validation. Enforce the bound while consuming the stream.
        val bytes = FileInputStream(file).use { input ->
            val output = java.io.ByteArrayOutputStream(minOf(file.length(), maxBytes).toInt())
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(total <= maxBytes - count) { "File exceeds the read size limit" }
                output.write(buffer, 0, count)
                total += count
            }
            output.toByteArray()
        }
        require(bytes.none { it == 0.toByte() }) { "Binary files cannot be opened as text" }
        return bytes.toString(Charsets.UTF_8)
    }

    /** expectedSha256 prevents overwriting a file changed since it was opened. */
    fun write(relativePath: String, text: String, expectedSha256: String? = null, createOnly: Boolean = false) {
        val destination = resolve(relativePath, allowMissingLeaf = true)
        val parent = destination.parentFile?.canonicalFile
            ?: throw IllegalArgumentException("Invalid destination")
        require(parent.isDirectory && parent.canWrite() && isInsideWorkspace(parent, allowRoot = true)) {
            "Destination directory is outside the workspace or not writable"
        }
        if (destination.exists()) {
            require(!createOnly) { "A file with this name already exists" }
            require(destination.isFile && destination.canWrite()) { "Destination is not a writable file" }
            require(isInsideWorkspace(destination)) { "Destination escapes the workspace" }
            require(expectedSha256 != null) { "File version is unavailable; reload before saving" }
            require(sha256(destination) == expectedSha256) {
                "File changed since it was opened; reload before saving"
            }
        } else {
            require(expectedSha256 == null) { "File was removed since it was opened" }
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_WRITE_BYTES) { "File exceeds the write size limit" }
        val temporary = File(parent, ".dsh-${System.nanoTime()}.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            require(temporary.renameTo(destination)) { "Atomic file replacement failed" }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    fun sha256(relativePath: String): String = sha256(resolve(relativePath))

    private fun resolve(relativePath: String, allowMissingLeaf: Boolean = false): File {
        require(!relativePath.startsWith("/") && !relativePath.contains('\\')) {
            "Absolute and Windows-style paths are not allowed"
        }
        val segments = relativePath.split('/').filter { it.isNotEmpty() }
        require(segments.none { it == "." || it == ".." || it.contains('\u0000') }) {
            "Path traversal is not allowed"
        }
        val target = if (segments.isEmpty()) root else segments.fold(root) { parent, segment ->
            File(parent, segment)
        }
        val lexical = target.absoluteFile
        val canonical = target.canonicalFile
        require(canonical.path == lexical.path || (!target.exists() && allowMissingLeaf &&
            target.parentFile?.canonicalFile?.path == target.parentFile?.absoluteFile?.path)) {
            "Symbolic links are not allowed in workspace paths"
        }
        require(isInsideWorkspace(canonical, allowRoot = true)) { "Path escapes the workspace" }
        if (!allowMissingLeaf) require(target.exists()) { "Path does not exist" }
        return canonical
    }

    private fun isInsideWorkspace(file: File, allowRoot: Boolean = false): Boolean {
        val path = file.canonicalPath
        return if (allowRoot && path == root.path) true
        else path.startsWith(root.path + File.separator)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_READ_BYTES = 1024L * 1024L
        const val MAX_WRITE_BYTES = 1024L * 1024L
    }
}

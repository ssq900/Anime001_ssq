package com.dsh.mobile

import android.annotation.TargetApi
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Publishes a fully verified runtime by atomically replacing one version-state pointer.
 * Version directories are immutable and retained so the previous runtime can be restored.
 */
@TargetApi(26)
object LocalRuntimeActivation {
    private data class RuntimePointer(val active: String?, val previous: String?)

    @JvmStatic
    fun activate(runtimeRoot: File, stagingDirectory: File, manifest: LocalRuntimeManifest): File {
        require(runtimeRoot.isDirectory || runtimeRoot.mkdirs()) { "Runtime root is unavailable" }
        val root = runtimeRoot.canonicalFile
        val stagingRoot = File(root, "staging").canonicalFile
        val staging = stagingDirectory.canonicalFile
        require(staging.path.startsWith(stagingRoot.path + File.separator)) {
            "Staging directory must be inside the runtime staging area"
        }
        require(staging.isDirectory) { "Runtime staging directory is missing" }

        LocalRuntimePermissions.applyExecutables(staging, manifest)
        manifest.executablePaths.forEach { relative ->
            require(File(staging, relative).isFile) { "Runtime executable is missing: " + relative }
        }

        val versions = File(root, "versions")
        require(versions.isDirectory || versions.mkdirs()) { "Cannot create runtime versions directory" }
        val versionName = manifest.runtimeVersion + "-" + manifest.abi
        require(isValidVersionName(versionName)) { "Invalid runtime version directory" }
        val destination = File(versions, versionName)
        require(!destination.exists()) { "This runtime version is already installed" }

        Files.move(staging.toPath(), destination.toPath(), ATOMIC_MOVE)
        try {
            val pointerFile = File(root, POINTER_FILE)
            val current = readPointer(pointerFile)
            writePointer(
                pointerFile,
                active = versionName,
                previous = current.active ?: current.previous
            )
            return destination
        } catch (failure: Exception) {
            destination.deleteRecursively()
            throw failure
        }
    }

    @JvmStatic
    fun rollback(runtimeRoot: File): File {
        val root = runtimeRoot.canonicalFile
        val pointerFile = File(root, POINTER_FILE)
        val state = readPointer(pointerFile)
        val previous = state.previous ?: throw IllegalStateException("No previous runtime is available")
        val versions = File(root, "versions").canonicalFile
        val destination = File(versions, previous).canonicalFile
        require(destination.path.startsWith(versions.path + File.separator)) {
            "Previous runtime pointer is invalid"
        }
        require(destination.isDirectory) { "Previous runtime directory is missing" }
        writePointer(pointerFile, active = previous, previous = state.active)
        return destination
    }

    @JvmStatic
    fun activeRuntime(runtimeRoot: File): File? {
        val root = runtimeRoot.canonicalFile
        val version = readPointer(File(root, POINTER_FILE)).active ?: return null
        val versions = File(root, "versions").canonicalFile
        val active = File(versions, version).canonicalFile
        require(active.path.startsWith(versions.path + File.separator)) { "Active runtime pointer is invalid" }
        return active.takeIf { it.isDirectory }
    }

    private fun readPointer(file: File): RuntimePointer {
        if (!file.isFile) return RuntimePointer(null, null)
        val lines = file.readLines(Charsets.UTF_8)
        require(lines.size == 2) { "Runtime state pointer is malformed" }
        val active = lines[0].takeIf { it.isNotBlank() }
        val previous = lines[1].takeIf { it.isNotBlank() }
        require(active == null || isValidVersionName(active)) { "Active runtime pointer is invalid" }
        require(previous == null || isValidVersionName(previous)) { "Previous runtime pointer is invalid" }
        return RuntimePointer(active, previous)
    }

    private fun writePointer(file: File, active: String, previous: String?) {
        require(isValidVersionName(active))
        require(previous == null || isValidVersionName(previous))
        val temporary = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temporary, false).use { output ->
            output.write((active + "\n" + (previous ?: "") + "\n").toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        try {
            Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (failure: Exception) {
            temporary.delete()
            throw failure
        }
    }

    private fun isValidVersionName(value: String): Boolean =
        value.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$"))

    private const val POINTER_FILE = "runtime-state"
}

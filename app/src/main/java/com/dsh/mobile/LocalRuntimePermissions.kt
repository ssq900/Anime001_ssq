package com.dsh.mobile

import java.io.File

/** Applies owner-only execute permission to paths explicitly covered by the signed manifest. */
object LocalRuntimePermissions {
    @JvmStatic
    fun applyExecutables(stagingRoot: File, manifest: LocalRuntimeManifest): List<File> {
        require(stagingRoot.isDirectory) { "Runtime staging directory is missing" }
        val root = stagingRoot.canonicalFile
        val rootPrefix = root.path + File.separator
        val applied = ArrayList<File>(manifest.executablePaths.size)

        manifest.executablePaths.forEach { relative ->
            require(relative.isNotBlank() && !relative.startsWith("/") && !relative.contains('\\')) {
                "Invalid executable path"
            }
            val target = File(root, relative)
            val canonical = target.canonicalFile
            require(canonical.path.startsWith(rootPrefix)) { "Executable path escapes runtime root" }
            require(target.isFile) { "Declared runtime executable is missing" }
            require(target.setExecutable(true, true) && target.canExecute()) {
                "Cannot mark runtime executable"
            }
            applied.add(target)
        }
        return applied
    }
}

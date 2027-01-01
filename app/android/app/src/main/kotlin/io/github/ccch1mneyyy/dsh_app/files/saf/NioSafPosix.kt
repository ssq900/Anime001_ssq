package io.github.ccch1mneyyy.dsh_app.files.saf

import io.github.ccch1mneyyy.dsh_app.compat.toCompatPath

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import io.github.ccch1mneyyy.dsh_app.compat.Files
import io.github.ccch1mneyyy.dsh_app.compat.LinkOption.NOFOLLOW_LINKS
import io.github.ccch1mneyyy.dsh_app.compat.NoSuchFileException
import io.github.ccch1mneyyy.dsh_app.compat.StandardCopyOption.ATOMIC_MOVE
import io.github.ccch1mneyyy.dsh_app.compat.StandardOpenOption.APPEND
import io.github.ccch1mneyyy.dsh_app.compat.StandardOpenOption.TRUNCATE_EXISTING
import io.github.ccch1mneyyy.dsh_app.compat.StandardOpenOption.WRITE
import io.github.ccch1mneyyy.dsh_app.compat.FileTime
import io.github.ccch1mneyyy.dsh_app.compat.PosixFilePermissions

/** POSIX JVM implementation; Android uses OsSafPosix for native errno and stat values. */
class NioSafPosix : SafPosix {
    override fun lstat(file: File): SafStat? = try {
        val attrs = Files.readAttributes(file.toCompatPath(), "unix:mode,size,lastModifiedTime,dev,ino", NOFOLLOW_LINKS)
        SafStat(
            (attrs.getValue("mode") as Number).toInt(),
            (attrs.getValue("size") as Number).toLong(),
            (attrs.getValue("lastModifiedTime") as FileTime).toMillis(),
            (attrs.getValue("dev") as Number).toLong(),
            (attrs.getValue("ino") as Number).toLong(),
        )
    } catch (_: NoSuchFileException) { null }

    override fun readlink(file: File): String = Files.readSymbolicLink(file.toCompatPath()).toString()

    override fun list(directory: File): List<String> = Files.newDirectoryStream(directory.toCompatPath()).use { entries ->
        entries.map { it.fileName.toString() }
    }

    override fun chmod(file: File, mode: Int) {
        Files.setAttribute(file.toCompatPath(), "unix:mode", mode and 0xfff, NOFOLLOW_LINKS)
    }

    override fun unlink(file: File) { Files.delete(file.toCompatPath()) }
    override fun rmdir(directory: File) { Files.delete(directory.toCompatPath()) }

    override fun mkdir(directory: File, mode: Int) {
        Files.createDirectory(directory.toCompatPath(), permissions(mode))
        chmod(directory, mode)
    }

    override fun rename(source: File, target: File, replace: Boolean) {
        if (replace) Files.move(source.toCompatPath(), target.toCompatPath(), ATOMIC_MOVE)
        else Files.move(source.toCompatPath(), target.toCompatPath())
    }

    override fun createFile(file: File, mode: Int) {
        Files.createFile(file.toCompatPath(), permissions(mode))
        chmod(file, mode)
    }

    override fun input(file: File): InputStream = Files.newInputStream(file.toCompatPath(), NOFOLLOW_LINKS)

    override fun output(file: File, append: Boolean): OutputStream =
        Files.newOutputStream(file.toCompatPath(), WRITE, if (append) APPEND else TRUNCATE_EXISTING, NOFOLLOW_LINKS)

    private fun permissions(mode: Int) = PosixFilePermissions.asFileAttribute(
        PosixFilePermissions.fromString(buildString {
            for (shift in listOf(6, 3, 0)) {
                val bits = (mode shr shift) and 7
                append(if (bits and 4 != 0) 'r' else '-')
                append(if (bits and 2 != 0) 'w' else '-')
                append(if (bits and 1 != 0) 'x' else '-')
            }
        }),
    )
}

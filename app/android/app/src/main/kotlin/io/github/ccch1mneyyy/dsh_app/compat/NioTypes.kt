package io.github.ccch1mneyyy.dsh_app.compat

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit

/** API 25 stand-ins for the java.nio.file types (available only from API 26). */

interface OpenOption
interface CopyOption

enum class LinkOption : OpenOption, CopyOption { NOFOLLOW_LINKS }

enum class StandardOpenOption : OpenOption {
    READ, WRITE, APPEND, TRUNCATE_EXISTING, CREATE, CREATE_NEW, DELETE_ON_CLOSE, SPARSE, SYNC, DSYNC
}

enum class StandardCopyOption : CopyOption { REPLACE_EXISTING, COPY_ATTRIBUTES, ATOMIC_MOVE }

enum class FileVisitOption { FOLLOW_LINKS }

enum class FileVisitResult { CONTINUE, TERMINATE, SKIP_SUBTREE, SKIP_SIBLINGS }

interface FileVisitor<T> {
    fun preVisitDirectory(dir: T, attrs: BasicFileAttributes): FileVisitResult
    fun visitFile(file: T, attrs: BasicFileAttributes): FileVisitResult
    fun visitFileFailed(file: T, exc: IOException): FileVisitResult
    fun postVisitDirectory(dir: T, exc: IOException?): FileVisitResult
}

open class SimpleFileVisitor<T> : FileVisitor<T> {
    override fun preVisitDirectory(dir: T, attrs: BasicFileAttributes): FileVisitResult = FileVisitResult.CONTINUE
    override fun visitFile(file: T, attrs: BasicFileAttributes): FileVisitResult = FileVisitResult.CONTINUE
    override fun visitFileFailed(file: T, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
    override fun postVisitDirectory(dir: T, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
}

interface DirectoryStream<T> : Closeable, Iterable<T> {
    interface Filter<T> {
        fun accept(entry: T): Boolean
    }
}

interface FileAttribute<T> {
    fun name(): String
    fun value(): T
}

open class FileSystemException(
    private val file: String?,
    private val other: String? = null,
    private val reason: String? = null,
) : IOException(reason ?: file) {
    fun getFile(): String? = file
    fun getOtherFile(): String? = other
    fun getReason(): String? = reason
}

class NoSuchFileException(file: String, other: String? = null, reason: String? = null) :
    FileSystemException(file, other, reason)

class FileAlreadyExistsException(file: String, other: String? = null, reason: String? = null) :
    FileSystemException(file, other, reason)

class NotDirectoryException(file: String) : FileSystemException(file, null, "Not a directory")

class DirectoryNotEmptyException(file: String) : FileSystemException(file, null, "Directory not empty")

class NotLinkException(file: String, other: String? = null, reason: String? = null) :
    FileSystemException(file, other, reason)

class AtomicMoveNotSupportedException(source: String, target: String, reason: String?) :
    FileSystemException(source, target, reason)

class AccessDeniedException(file: String, other: String? = null, reason: String? = null) :
    FileSystemException(file, other, reason)

class DirectoryIteratorException(cause: IOException) : RuntimeException(cause)

class FileTime(private val millis: Long) : Comparable<FileTime> {
    fun toMillis(): Long = millis
    fun to(unit: TimeUnit): Long = unit.convert(millis, TimeUnit.MILLISECONDS)
    override fun compareTo(other: FileTime): Int = millis.compareTo(other.millis)
    override fun equals(other: Any?): Boolean = other is FileTime && other.millis == millis
    override fun hashCode(): Int = millis.hashCode()
    override fun toString(): String = "FileTime($millis)"
}

enum class PosixFilePermission {
    OWNER_READ, OWNER_WRITE, OWNER_EXECUTE,
    GROUP_READ, GROUP_WRITE, GROUP_EXECUTE,
    OTHERS_READ, OTHERS_WRITE, OTHERS_EXECUTE,
}

object PosixFilePermissions {
    fun fromString(perms: String): Set<PosixFilePermission> {
        require(perms.length == 9) { "Invalid mode: $perms" }
        val out = LinkedHashSet<PosixFilePermission>()
        val table = arrayOf(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE,
        )
        for (i in 0 until 9) if (perms[i] != '-') out.add(table[i])
        return out
    }

    fun toString(perms: Set<PosixFilePermission>): String = buildString {
        for (p in PosixFilePermission.values()) append(if (p in perms) "rwx"[(p.ordinal % 3)] else '-')
    }

    fun asFileAttribute(perms: Set<PosixFilePermission>): FileAttribute<Set<PosixFilePermission>> =
        object : FileAttribute<Set<PosixFilePermission>> {
            override fun name(): String = "posix:permissions"
            override fun value(): Set<PosixFilePermission> = perms
        }
}

interface BasicFileAttributes {
    fun lastModifiedTime(): FileTime
    fun lastAccessTime(): FileTime
    fun creationTime(): FileTime
    val isRegularFile: Boolean
    val isDirectory: Boolean
    val isSymbolicLink: Boolean
    val isOther: Boolean
    fun size(): Long
    fun fileKey(): Any?
}

interface BasicFileAttributeView {
    fun name(): String = "basic"
    fun readAttributes(): BasicFileAttributes
}

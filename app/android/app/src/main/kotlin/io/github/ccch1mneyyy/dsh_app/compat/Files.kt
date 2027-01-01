package io.github.ccch1mneyyy.dsh_app.compat

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Random

/**
 * API 25 replacement for io.github.ccch1mneyyy.dsh_app.compat.Files, backed by android.system.Os so symlink
 * semantics (lstat/readlink/symlink, NOFOLLOW_LINKS, dangling links) stay identical to
 * what the runtime layout and the rootfs unpacker expect on newer Android.
 */
object Files {
    private val random = Random()

    // ---- stat helpers ----

    private fun lstatOrNull(p: Path): StructStat? = try {
        Os.lstat(p.value)
    } catch (e: ErrnoException) {
        if (e.errno == OsConstants.ENOENT || e.errno == OsConstants.ENOTDIR) null else throw e
    }

    private fun statOrThrow(p: Path, follow: Boolean): StructStat = try {
        if (follow) Os.stat(p.value) else Os.lstat(p.value)
    } catch (e: ErrnoException) {
        throw ioError("stat", p, e)
    }

    private fun lstatOrThrow(p: Path): StructStat = statOrThrow(p, false)

    private fun ioError(op: String, p: Path, e: ErrnoException): IOException = when (e.errno) {
        OsConstants.ENOENT -> NoSuchFileException(p.value)
        OsConstants.EEXIST -> FileAlreadyExistsException(p.value)
        OsConstants.ENOTDIR -> NotDirectoryException(p.value)
        OsConstants.ENOTEMPTY -> DirectoryNotEmptyException(p.value)
        OsConstants.EACCES, OsConstants.EPERM -> AccessDeniedException(p.value)
        OsConstants.ELOOP -> FileSystemException(p.value, null, "Too many levels of symbolic links")
        else -> IOException("$op ${p.value}: ${e.message}", e)
    }

    private fun isDir(mode: Int) = OsConstants.S_ISDIR(mode)
    private fun isLink(mode: Int) = OsConstants.S_ISLNK(mode)
    private fun isReg(mode: Int) = OsConstants.S_ISREG(mode)

    private class Attrs(private val st: StructStat) : BasicFileAttributes {
        override fun lastModifiedTime(): FileTime = FileTime(st.st_mtime * 1000)
        override fun lastAccessTime(): FileTime = FileTime(st.st_atime * 1000)
        override fun creationTime(): FileTime = FileTime(st.st_ctime * 1000)
        override val isRegularFile: Boolean get() = isReg(st.st_mode)
        override val isDirectory: Boolean get() = isDir(st.st_mode)
        override val isSymbolicLink: Boolean get() = isLink(st.st_mode)
        override val isOther: Boolean get() = !isReg(st.st_mode) && !isDir(st.st_mode) && !isLink(st.st_mode)
        override fun size(): Long = st.st_size
        override fun fileKey(): Any = FileKey(st.st_dev, st.st_ino)
    }

    private data class FileKey(val dev: Long, val ino: Long)

    // ---- queries ----

    fun exists(path: Path, vararg options: LinkOption): Boolean = try {
        if (LinkOption.NOFOLLOW_LINKS in options) Os.lstat(path.value) else Os.stat(path.value)
        true
    } catch (_: ErrnoException) {
        false
    }

    fun notExists(path: Path, vararg options: LinkOption): Boolean = !exists(path, *options)

    fun isDirectory(path: Path, vararg options: LinkOption): Boolean = try {
        val st = if (LinkOption.NOFOLLOW_LINKS in options) Os.lstat(path.value) else Os.stat(path.value)
        isDir(st.st_mode)
    } catch (_: ErrnoException) {
        false
    }

    fun isRegularFile(path: Path, vararg options: LinkOption): Boolean = try {
        val st = if (LinkOption.NOFOLLOW_LINKS in options) Os.lstat(path.value) else Os.stat(path.value)
        isReg(st.st_mode)
    } catch (_: ErrnoException) {
        false
    }

    fun isSymbolicLink(path: Path): Boolean = try {
        isLink(Os.lstat(path.value).st_mode)
    } catch (_: ErrnoException) {
        false
    }

    fun isExecutable(path: Path): Boolean = try {
        Os.access(path.value, OsConstants.X_OK)
    } catch (_: ErrnoException) {
        false
    }

    fun size(path: Path): Long = statOrThrow(path, true).st_size

    // ---- attributes ----

    fun readAttributes(path: Path, attributes: String, vararg options: LinkOption): Map<String, Any> {
        val follow = LinkOption.NOFOLLOW_LINKS !in options
        val st = statOrThrow(path, follow)
        val attrs = Attrs(st)
        val out = HashMap<String, Any>()
        fun put(key: String) {
            when (key) {
                "mode" -> out["mode"] = st.st_mode
                "size" -> out["size"] = st.st_size
                "lastModifiedTime" -> out["lastModifiedTime"] = attrs.lastModifiedTime()
                "lastAccessTime" -> out["lastAccessTime"] = attrs.lastAccessTime()
                "creationTime" -> out["creationTime"] = attrs.creationTime()
                "dev" -> out["dev"] = st.st_dev
                "ino" -> out["ino"] = st.st_ino
                "isDirectory" -> out["isDirectory"] = attrs.isDirectory
                "isRegularFile" -> out["isRegularFile"] = attrs.isRegularFile
                "isSymbolicLink" -> out["isSymbolicLink"] = attrs.isSymbolicLink
                "isOther" -> out["isOther"] = attrs.isOther
                else -> throw IllegalArgumentException("Unsupported attribute: $key")
            }
        }
        for (raw in attributes.split(',')) {
            val key = raw.trim().substringAfter(':', raw.trim())
            if (key == "*") {
                for (k in listOf("mode", "size", "lastModifiedTime", "lastAccessTime", "creationTime", "dev", "ino",
                    "isDirectory", "isRegularFile", "isSymbolicLink", "isOther")) put(k)
            } else put(key)
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    fun <A : BasicFileAttributes> readAttributes(path: Path, type: Class<A>, vararg options: LinkOption): A {
        if (type != BasicFileAttributes::class.java) throw UnsupportedOperationException("Unsupported attribute type: $type")
        val follow = LinkOption.NOFOLLOW_LINKS !in options
        return Attrs(statOrThrow(path, follow)) as A
    }

    fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption) {
        when (attribute.substringAfter(':', attribute)) {
            "mode" -> chmod(path, (value as Number).toInt() and 0xfff)
            else -> throw IllegalArgumentException("Unsupported attribute: $attribute")
        }
    }

    fun getPosixFilePermissions(path: Path, vararg options: LinkOption): Set<PosixFilePermission> {
        val st = statOrThrow(path, LinkOption.NOFOLLOW_LINKS !in options)
        return permissionsFromMode(st.st_mode)
    }

    private fun permissionsFromMode(mode: Int): Set<PosixFilePermission> {
        val out = LinkedHashSet<PosixFilePermission>()
        val table = arrayOf(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE,
        )
        for (i in 0 until 9) {
            val bit = 1 shl (8 - i)
            if (mode and bit != 0) out.add(table[i])
        }
        return out
    }

    private fun modeFromAttributes(attrs: Array<out FileAttribute<*>>, defaultMode: Int): Int? {
        for (attr in attrs) {
            if (attr.name() == "posix:permissions") {
                @Suppress("UNCHECKED_CAST")
                val perms = attr.value() as Set<PosixFilePermission>
                var mode = 0
                for (p in perms) mode = mode or (1 shl (8 - p.ordinal))
                return mode
            }
        }
        return null
    }

    private fun chmod(path: Path, mode: Int) {
        try {
            Os.chmod(path.value, mode)
        } catch (e: ErrnoException) {
            throw ioError("chmod", path, e)
        }
    }

    // ---- create / delete ----

    fun createDirectory(path: Path, vararg attrs: FileAttribute<*>) {
        val mode = modeFromAttributes(attrs, 0777)
        try {
            Os.mkdir(path.value, mode ?: 0777)
        } catch (e: ErrnoException) {
            throw ioError("mkdir", path, e)
        }
        if (mode != null) chmod(path, mode)
    }

    fun createDirectories(path: Path, vararg attrs: FileAttribute<*>) {
        val absolute = path.isAbsolute
        val parts = path.value.split('/').filter { it.isNotEmpty() && it != "." }
        var current = if (absolute) "/" else ""
        for (part in parts) {
            current = if (current.isEmpty()) part else if (current == "/") "/$part" else "$current/$part"
            val p = Path(current)
            if (part == "..") continue
            if (exists(p, LinkOption.NOFOLLOW_LINKS)) {
                if (!isDirectory(p, LinkOption.NOFOLLOW_LINKS)) throw FileAlreadyExistsException(p.value)
            } else {
                try {
                    Os.mkdir(p.value, 0777)
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EEXIST) throw ioError("mkdir", p, e)
                }
            }
        }
        val mode = modeFromAttributes(attrs, 0777)
        if (mode != null) chmod(path, mode)
    }

    fun createFile(path: Path, vararg attrs: FileAttribute<*>) {
        val mode = modeFromAttributes(attrs, 0666)
        val fd = try {
            Os.open(path.value, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, mode ?: 0666)
        } catch (e: ErrnoException) {
            throw ioError("open", path, e)
        }
        Os.close(fd)
        if (mode != null) chmod(path, mode)
    }

    private fun randomName(prefix: String, suffix: String): String =
        prefix + java.lang.Long.toHexString(random.nextLong() and Long.MAX_VALUE).take(12) + suffix

    fun createTempFile(dir: Path?, prefix: String, suffix: String?, vararg attrs: FileAttribute<*>): Path {
        require(prefix.length >= 3) { "Prefix string too short" }
        val base = dir ?: Path(System.getProperty("java.io.tmpdir") ?: "/tmp")
        val tail = suffix ?: ".tmp"
        val mode = modeFromAttributes(attrs, 0600)
        repeat(100) {
            val candidate = base.resolve(randomName(prefix, tail))
            try {
                val fd = Os.open(candidate.value, OsConstants.O_RDWR or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, mode ?: 0600)
                Os.close(fd)
                if (mode != null) chmod(candidate, mode)
                return candidate
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EEXIST) throw ioError("open", candidate, e)
            }
        }
        throw IOException("Unable to create temporary file in ${base.value}")
    }

    fun createTempDirectory(dir: Path?, prefix: String, vararg attrs: FileAttribute<*>): Path {
        val base = dir ?: Path(System.getProperty("java.io.tmpdir") ?: "/tmp")
        val mode = modeFromAttributes(attrs, 0700)
        repeat(100) {
            val candidate = base.resolve(randomName(prefix, ""))
            try {
                Os.mkdir(candidate.value, mode ?: 0700)
                if (mode != null) chmod(candidate, mode)
                return candidate
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EEXIST) throw ioError("mkdir", candidate, e)
            }
        }
        throw IOException("Unable to create temporary directory in ${base.value}")
    }

    private fun deleteInternal(path: Path, st: StructStat): Boolean {
        if (isDir(st.st_mode)) {
            val children = File(path.value).list()
            if (children != null && children.isNotEmpty()) throw DirectoryNotEmptyException(path.value)
        }
        if (File(path.value).delete()) return true
        if (lstatOrNull(path) == null) return false
        if (isDir(st.st_mode) && File(path.value).list()?.isNotEmpty() == true) throw DirectoryNotEmptyException(path.value)
        throw AccessDeniedException(path.value)
    }

    fun delete(path: Path) {
        val st = lstatOrNull(path) ?: throw NoSuchFileException(path.value)
        deleteInternal(path, st)
    }

    fun deleteIfExists(path: Path): Boolean {
        val st = lstatOrNull(path) ?: return false
        return deleteInternal(path, st)
    }

    // ---- move / copy ----

    fun move(source: Path, target: Path, vararg options: CopyOption): Path {
        val replace = StandardCopyOption.REPLACE_EXISTING in options
        val atomic = StandardCopyOption.ATOMIC_MOVE in options
        val src = lstatOrNull(source) ?: throw NoSuchFileException(source.value)
        if (source == target) return target
        val dst = lstatOrNull(target)
        if (!atomic && dst != null) {
            if (!replace) throw FileAlreadyExistsException(target.value)
            if (isDir(dst.st_mode) && !isDir(src.st_mode)) {
                val children = File(target.value).list()
                if (children == null || children.isNotEmpty()) throw DirectoryNotEmptyException(target.value)
                if (!File(target.value).delete()) throw AccessDeniedException(target.value)
            } else if (!isDir(dst.st_mode) && isDir(src.st_mode)) {
                throw FileAlreadyExistsException(target.value)
            }
        }
        try {
            Os.rename(source.value, target.value)
        } catch (e: ErrnoException) {
            when (e.errno) {
                OsConstants.EXDEV -> {
                    if (atomic) throw AtomicMoveNotSupportedException(source.value, target.value, "cross-device move")
                    copy(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
                    deleteTree(source)
                }
                OsConstants.ENOTEMPTY -> throw DirectoryNotEmptyException(target.value)
                OsConstants.EEXIST -> throw FileAlreadyExistsException(target.value)
                OsConstants.ENOTDIR -> throw DirectoryNotEmptyException(target.value)
                else -> throw ioError("rename", target, e)
            }
        }
        return target
    }

    private fun deleteTree(path: Path) {
        val st = lstatOrNull(path) ?: return
        if (isDir(st.st_mode)) {
            File(path.value).list()?.forEach { deleteTree(path.resolve(it)) }
            deleteIfExists(path)
        } else {
            deleteIfExists(path)
        }
    }

    fun copy(source: Path, target: Path, vararg options: CopyOption): Path {
        val replace = StandardCopyOption.REPLACE_EXISTING in options
        val copyAttrs = StandardCopyOption.COPY_ATTRIBUTES in options
        val noFollow = LinkOption.NOFOLLOW_LINKS in options
        val src = lstatOrThrow(source)
        val srcIsLink = isLink(src.st_mode)
        if (srcIsLink && noFollow) {
            val existing = lstatOrNull(target)
            if (existing != null) {
                if (!replace) throw FileAlreadyExistsException(target.value)
                deleteInternal(target, existing)
            }
            val linkTarget = try {
                Os.readlink(source.value)
            } catch (e: ErrnoException) {
                throw ioError("readlink", source, e)
            }
            try {
                Os.symlink(linkTarget, target.value)
            } catch (e: ErrnoException) {
                throw ioError("symlink", target, e)
            }
            return target
        }
        val existing = lstatOrNull(target)
        if (existing != null) {
            if (!replace) throw FileAlreadyExistsException(target.value)
            if (isDir(existing.st_mode) && !isDir(src.st_mode)) throw DirectoryNotEmptyException(target.value)
        }
        if (isDir(src.st_mode)) {
            if (existing == null) {
                try {
                    Os.mkdir(target.value, 0777)
                } catch (e: ErrnoException) {
                    throw ioError("mkdir", target, e)
                }
            }
            if (copyAttrs) copyMeta(source, target, src)
            return target
        }
        // Follows a symlink source (the NOFOLLOW case was handled above).
        val mode = if (copyAttrs) src.st_mode and 0xfff else 0666
        val outFd = try {
            Os.open(target.value, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_TRUNC, mode)
        } catch (e: ErrnoException) {
            throw ioError("open", target, e)
        }
        try {
            FileInputStream(source.value).use { input ->
                FileOutputStream(outFd).use { output -> input.copyTo(output, 1 shl 16) }
            }
        } catch (e: IOException) {
            throw e
        }
        if (copyAttrs) copyMeta(source, target, src)
        return target
    }

    private fun copyMeta(source: Path, target: Path, st: StructStat) {
        runCatching { Os.chmod(target.value, st.st_mode and 0xfff) }
        runCatching { File(target.value).setLastModified(st.st_mtime * 1000) }
    }

    // ---- streams ----

    fun newInputStream(path: Path, vararg options: OpenOption): InputStream {
        val noFollow = LinkOption.NOFOLLOW_LINKS in options
        val st = statOrThrow(path, !noFollow)
        if (isDir(st.st_mode)) throw IOException("Is a directory: ${path.value}")
        var flags = OsConstants.O_RDONLY
        if (noFollow) flags = flags or OsConstants.O_NOFOLLOW
        val fd = try {
            Os.open(path.value, flags, 0)
        } catch (e: ErrnoException) {
            throw ioError("open", path, e)
        }
        if (StandardOpenOption.DELETE_ON_CLOSE in options) runCatching { File(path.value).delete() }
        return FileInputStream(fd)
    }

    fun newOutputStream(path: Path, vararg options: OpenOption): OutputStream {
        val set = options.toSet()
        val noFollow = LinkOption.NOFOLLOW_LINKS in set
        var flags = if (StandardOpenOption.READ in set) OsConstants.O_RDWR else OsConstants.O_WRONLY
        if (set.isEmpty()) {
            flags = flags or OsConstants.O_CREAT or OsConstants.O_TRUNC
        } else {
            if (StandardOpenOption.APPEND in set) flags = flags or OsConstants.O_APPEND or OsConstants.O_CREAT
            if (StandardOpenOption.TRUNCATE_EXISTING in set && StandardOpenOption.APPEND !in set) flags = flags or OsConstants.O_TRUNC
            if (StandardOpenOption.CREATE_NEW in set) flags = flags or OsConstants.O_CREAT or OsConstants.O_EXCL
            else if (StandardOpenOption.CREATE in set) flags = flags or OsConstants.O_CREAT
        }
        if (noFollow) flags = flags or OsConstants.O_NOFOLLOW
        val st = lstatOrNull(path)
        if (st != null && isDir(st.st_mode)) throw IOException("Is a directory: ${path.value}")
        val fd = try {
            Os.open(path.value, flags, 0666)
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.EEXIST) throw FileAlreadyExistsException(path.value)
            throw ioError("open", path, e)
        }
        if (StandardOpenOption.DELETE_ON_CLOSE in set) runCatching { File(path.value).delete() }
        return FileOutputStream(fd)
    }

    fun readAllBytes(path: Path): ByteArray = newInputStream(path).use { it.readBytes() }

    // ---- directories / walking ----

    fun newDirectoryStream(dir: Path): DirectoryStream<Path> = newDirectoryStream(dir, null)

    fun newDirectoryStream(dir: Path, glob: String): DirectoryStream<Path> = newDirectoryStream(dir, globToRegex(glob))

    private fun newDirectoryStream(dir: Path, filter: Regex?): DirectoryStream<Path> {
        val st = lstatOrNull(dir) ?: throw NoSuchFileException(dir.value)
        if (!isDir(st.st_mode)) throw NotDirectoryException(dir.value)
        val names = File(dir.value).list() ?: throw IOException("Cannot list directory: ${dir.value}")
        val entries = names.filter { filter == null || filter.matches(it) }.map { dir.resolve(it) }
        return object : DirectoryStream<Path> {
            override fun iterator(): Iterator<Path> = entries.iterator()
            override fun close() {}
        }
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < glob.length) {
            val c = glob[i]
            when (c) {
                '*' -> sb.append("[^/]*")
                '?' -> sb.append("[^/]")
                '[' -> {
                    val end = glob.indexOf(']', i + 1)
                    if (end < 0) sb.append("\\[")
                    else {
                        var cls = glob.substring(i + 1, end)
                        if (cls.startsWith("!")) cls = "^" + cls.substring(1)
                        sb.append('[').append(cls).append(']')
                        i = end
                    }
                }
                '{' -> {
                    val end = glob.indexOf('}', i + 1)
                    if (end < 0) sb.append("\\{")
                    else {
                        sb.append("(?:").append(glob.substring(i + 1, end).split(',').joinToString("|") { Regex.escape(it) }).append(")")
                        i = end
                    }
                }
                '\\' -> {
                    i++
                    if (i < glob.length) sb.append(Regex.escape(glob[i].toString()))
                }
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        sb.append("$")
        return Regex(sb.toString())
    }

    fun walkFileTree(start: Path, visitor: FileVisitor<Path>): Path =
        walkFileTree(start, emptySet(), Int.MAX_VALUE, visitor)

    fun walkFileTree(start: Path, options: Set<FileVisitOption>, maxDepth: Int, visitor: FileVisitor<Path>): Path {
        val follow = FileVisitOption.FOLLOW_LINKS in options
        try {
            walk(start, visitor, follow, 0, maxDepth)
        } catch (_: TerminateWalk) {
        }
        return start
    }

    private fun walk(dir: Path, visitor: FileVisitor<Path>, follow: Boolean, depth: Int, maxDepth: Int) {
        val st = try {
            if (follow) Os.stat(dir.value) else Os.lstat(dir.value)
        } catch (e: ErrnoException) {
            if (visitor.visitFileFailed(dir, ioError("stat", dir, e)) == FileVisitResult.TERMINATE) throw TerminateWalk()
            return
        }
        val attrs = Attrs(st)
        if (!attrs.isDirectory || depth >= maxDepth) {
            if (visitor.visitFile(dir, attrs) == FileVisitResult.TERMINATE) throw TerminateWalk()
            return
        }
        val names = try {
            File(dir.value).list() ?: throw IOException("Cannot list directory: ${dir.value}")
        } catch (e: IOException) {
            if (visitor.visitFileFailed(dir, e) == FileVisitResult.TERMINATE) throw TerminateWalk()
            return
        }
        val pre = visitor.preVisitDirectory(dir, attrs)
        if (pre == FileVisitResult.TERMINATE) throw TerminateWalk()
        if (pre == FileVisitResult.SKIP_SUBTREE || pre == FileVisitResult.SKIP_SIBLINGS) return
        var failure: IOException? = null
        try {
            for (name in names) {
                val child = dir.resolve(name)
                val childAttrs = try {
                    if (follow) Os.stat(child.value) else Os.lstat(child.value)
                } catch (e: ErrnoException) {
                    if (visitor.visitFileFailed(child, ioError("stat", child, e)) == FileVisitResult.TERMINATE) throw TerminateWalk()
                    continue
                }
                val ca = Attrs(childAttrs)
                if (ca.isDirectory) {
                    walk(child, visitor, follow, depth + 1, maxDepth)
                } else {
                    if (visitor.visitFile(child, ca) == FileVisitResult.TERMINATE) throw TerminateWalk()
                }
            }
        } catch (t: TerminateWalk) {
            throw t
        } catch (e: IOException) {
            failure = e
        }
        val post = visitor.postVisitDirectory(dir, failure)
        if (post == FileVisitResult.TERMINATE) throw TerminateWalk()
    }

    private class TerminateWalk : RuntimeException()
}

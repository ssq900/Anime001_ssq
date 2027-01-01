package io.github.ccch1mneyyy.dsh_app.compat

import io.github.ccch1mneyyy.dsh_app.compat.toCompatPath

import java.io.File

/**
 * API 25 replacement for io.github.ccch1mneyyy.dsh_app.compat.Path.
 *
 * Android only ships java.nio.file from API 26; this class mirrors the parts of the Unix
 * Path semantics the app relies on (lexical normalize, component-wise startsWith, symlink
 * aware sibling resolution) on top of plain strings, so the same source can run on 7.1.1.
 */
class Path internal constructor(internal val value: String) : Comparable<Path>, Iterable<Path> {

    val isAbsolute: Boolean get() = value.startsWith("/")

    private fun parts(): List<String> = value.split('/').filter { it.isNotEmpty() }

    fun resolve(other: String): Path = resolve(Path(other))

    fun resolve(other: Path): Path = when {
        other.isAbsolute -> other
        other.value.isEmpty() -> this
        value.isEmpty() -> other
        value.endsWith("/") -> Path(value + other.value)
        else -> Path("$value/${other.value}")
    }

    fun resolveSibling(other: String): Path = resolveSibling(Path(other))

    fun resolveSibling(other: Path): Path {
        val parent = parent ?: return other
        return parent.resolve(other)
    }

    fun normalize(): Path {
        if (value.isEmpty()) return this
        val absolute = isAbsolute
        val stack = ArrayList<String>()
        for (part in parts()) {
            when (part) {
                "." -> {}
                ".." -> {
                    if (stack.isNotEmpty() && stack.last() != "..") stack.removeAt(stack.size - 1)
                    else if (!absolute) stack.add("..")
                }
                else -> stack.add(part)
            }
        }
        val joined = stack.joinToString("/")
        return Path(if (absolute) "/$joined" else joined)
    }

    fun toAbsolutePath(): Path = if (isAbsolute) this else Path(File(value).absolutePath)

    fun toRealPath(): Path {
        if (!Files.exists(this, LinkOption.NOFOLLOW_LINKS)) throw NoSuchFileException(value)
        return Path(File(value).canonicalPath)
    }

    fun toFile(): File = File(value)

    val fileName: Path?
        get() {
            val parts = parts()
            return if (parts.isEmpty()) null else Path(parts.last())
        }

    val parent: Path?
        get() {
            val parts = parts()
            if (parts.isEmpty()) return null
            if (parts.size == 1) return if (isAbsolute) Path("/") else null
            val joined = parts.dropLast(1).joinToString("/")
            return Path(if (isAbsolute) "/$joined" else joined)
        }

    val nameCount: Int get() = parts().size

    fun getName(index: Int): Path = Path(parts()[index])

    fun startsWith(other: String): Boolean = startsWith(Path(other))

    fun startsWith(other: Path): Boolean {
        if (other.isAbsolute != isAbsolute) return false
        val mine = parts()
        val theirs = other.parts()
        if (theirs.size > mine.size) return false
        return (theirs.indices).all { mine[it] == theirs[it] }
    }

    fun endsWith(other: String): Boolean = endsWith(Path(other))

    fun endsWith(other: Path): Boolean {
        val mine = parts()
        val theirs = other.parts()
        if (theirs.size > mine.size) return false
        val offset = mine.size - theirs.size
        return theirs.indices.all { mine[offset + it] == theirs[it] }
    }

    fun relativize(other: Path): Path {
        if (isAbsolute != other.isAbsolute) throw IllegalArgumentException("different roots: $value and ${other.value}")
        val mine = parts()
        val theirs = other.parts()
        var common = 0
        while (common < mine.size && common < theirs.size && mine[common] == theirs[common]) common++
        val out = ArrayList<String>()
        repeat(mine.size - common) { out.add("..") }
        for (i in common until theirs.size) out.add(theirs[i])
        return Path(out.joinToString("/"))
    }

    override fun iterator(): Iterator<Path> = parts().map { Path(it) }.iterator()

    override fun toString(): String = value

    override fun compareTo(other: Path): Int = value.compareTo(other.value)

    override fun equals(other: Any?): Boolean =
        other is Path && normalize().value == other.normalize().value

    override fun hashCode(): Int = normalize().value.hashCode()

    companion object {
        fun of(first: String, vararg more: String): Path = Path((listOf(first) + more).joinToString("/"))
    }
}

/** Replaces java.io.File.toCompatPath(), which itself is API 26. */
fun File.toCompatPath(): Path = Path(path)

object Paths {
    @JvmStatic
    fun get(first: String, vararg more: String): Path = Path((listOf(first) + more).joinToString("/"))
}

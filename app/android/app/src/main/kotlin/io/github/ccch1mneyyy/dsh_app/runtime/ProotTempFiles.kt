package io.github.ccch1mneyyy.dsh_app.runtime

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

/**
 * PRoot names its private glue directory with the tracer's getpid() (proot-<pid>-<6 chars>).
 * A killed run leaves it behind; this removes those whose process is gone.
 *
 * Android 7.1.1 has no java.nio.file SecureDirectoryStream, so every step re-checks the
 * entry with lstat (no-follow) before descending and never follows a symlink.
 */
internal object ProotTempFiles {
    private val NAME = Regex("proot-([1-9][0-9]*)-[A-Za-z0-9]{6}")

    data class Result(val removed: Int, val incomplete: Boolean)

    /** A failed /proc observation must throw or return false, never mean that a process exited. */
    fun prune(directory: File, isProcessGone: (Int) -> Boolean): Result {
        var removed = 0
        var incomplete = false
        try {
            if (!isRealDirectory(directory) || !isRealDirectory(directory.parentFile)) return Result(0, true)
            val entries = directory.list() ?: return Result(0, true)
            for (name in entries) {
                val pid = NAME.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                val temp = File(directory, name)
                try {
                    if (!isRealDirectory(temp)) continue
                    val gone = try {
                        isProcessGone(pid)
                    } catch (_: Throwable) {
                        false
                    }
                    if (!gone) continue
                    if (clear(temp) && temp.delete()) removed++
                } catch (_: IOException) {
                    incomplete = true
                } catch (_: SecurityException) {
                    incomplete = true
                }
            }
        } catch (_: IOException) {
            incomplete = true
        } catch (_: SecurityException) {
            incomplete = true
        }
        return Result(removed, incomplete)
    }

    /** True for a directory that is not itself a symlink. */
    private fun isRealDirectory(file: File?): Boolean = try {
        file != null && OsConstants.S_ISDIR(Os.lstat(file.path).st_mode)
    } catch (_: ErrnoException) {
        false
    }

    /** Empties [directory] without following symlinks; returns whether every entry could be removed. */
    private fun clear(directory: File): Boolean {
        val entries = directory.list() ?: return false
        var ok = true
        for (name in entries) {
            val entry = File(directory, name)
            try {
                val st = Os.lstat(entry.path)
                if (OsConstants.S_ISDIR(st.st_mode)) {
                    if (!clear(entry) || !entry.delete()) ok = false
                } else if (!entry.delete()) {
                    ok = false
                }
            } catch (_: ErrnoException) {
                // Already gone is fine; anything else leaves the directory incomplete.
                if (entry.exists()) ok = false
            }
        }
        return ok
    }
}

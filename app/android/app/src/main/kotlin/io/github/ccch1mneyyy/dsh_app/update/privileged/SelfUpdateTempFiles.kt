package io.github.ccch1mneyyy.dsh_app.update.privileged

import io.github.ccch1mneyyy.dsh_app.compat.toCompatPath

import java.io.File
import io.github.ccch1mneyyy.dsh_app.compat.Files
import io.github.ccch1mneyyy.dsh_app.compat.LinkOption.NOFOLLOW_LINKS

/** Reclaims old helper snapshots before the single install worker creates its own directory. */
internal fun cleanupSelfUpdateDirectories(parent: File) {
    val names = Regex("dsh-self-update-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    parent.listFiles().orEmpty().filter { names.matches(it.name) }.forEach { directory ->
        runCatching {
            if (!Files.isDirectory(directory.toCompatPath(), NOFOLLOW_LINKS)) return@runCatching
            val apk = File(directory, "base.apk")
            if (Files.isRegularFile(apk.toCompatPath(), NOFOLLOW_LINKS)) apk.delete()
            directory.delete()
        }
    }
}

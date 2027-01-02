package com.hexadecinull.vineos.shizuku

import com.hexadecinull.vineos.data.models.ComponentType
import com.hexadecinull.vineos.data.models.SystemComponent
import java.io.File

object SystemComponents {
    private const val MAX_SCAN_ENTRIES = 4000

    fun parse(raw: String): List<SystemComponent> = raw.lineSequence().mapNotNull { line ->
        val parts = line.split('|')
        if (parts.size < 4) return@mapNotNull null
        val type = runCatching { ComponentType.valueOf(parts[0]) }.getOrNull() ?: return@mapNotNull null
        val size = parts[2].toLongOrNull() ?: 0L
        SystemComponent(
            type = type,
            relativePath = parts[1],
            sizeBytes = size,
            enabled = parts[3] == "1",
        )
    }.toList()

    fun format(components: List<SystemComponent>): String = buildString {
        components.forEach { component ->
            append(component.type.name).append('|').append(component.relativePath).append('|')
                .append(component.sizeBytes).append('|').append(if (component.enabled) '1' else '0').append('\n')
        }
    }

    // 扫描 system/apex、system/app 与 system/priv-app；禁用状态通过 .disabled 后缀区分
    fun scan(mountDir: File): List<SystemComponent> {
        val result = mutableListOf<SystemComponent>()
        val roots = listOf(
            "system/apex" to true,
            "system/app" to false,
            "system/priv-app" to false,
        )
        for ((relativeRoot, apexOnly) in roots) {
            val dir = File(mountDir, relativeRoot)
            if (!dir.isDirectory) continue
            dir.walkTopDown().forEach { file ->
                if (result.size >= MAX_SCAN_ENTRIES) return@forEach
                if (!file.isFile) return@forEach
                val name = file.name
                val enabled = !name.endsWith(".disabled")
                val baseName = if (enabled) name else name.removeSuffix(".disabled")
                val type = when {
                    baseName.endsWith(".apex") -> ComponentType.APEX
                    !apexOnly && baseName.endsWith(".apk") -> ComponentType.APK
                    else -> return@forEach
                }
                result += SystemComponent(
                    type = type,
                    relativePath = file.relativeTo(mountDir).path,
                    sizeBytes = file.length(),
                    enabled = enabled,
                )
            }
        }
        return result
    }

    fun toggle(mountDir: File, relativePath: String, enabled: Boolean): Boolean {
        if (relativePath.isBlank() || relativePath.contains("..")) return false
        return runCatching {
            val mountCanonical = mountDir.canonicalFile
            val source = File(mountCanonical, relativePath)
            if (!source.canonicalPath.startsWith(mountCanonical.path + File.separator)) return false
            val target = if (enabled) {
                if (!source.name.endsWith(".disabled")) return true
                File(source.parentFile, source.name.removeSuffix(".disabled"))
            } else {
                if (source.name.endsWith(".disabled")) return true
                File(source.parentFile, source.name + ".disabled")
            }
            source.renameTo(target)
        }.getOrDefault(false)
    }
}

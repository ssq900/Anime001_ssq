package com.hexadecinull.vineos.data.repository

import com.hexadecinull.vineos.data.models.ROMImage

// 内置 ROM 市场目录：覆盖 Android 10 至 17 的 AOSP / LineageOS / PixelOS 条目；下载地址由远程 manifest 提供，本地导入的镜像也可直接使用
object BuiltInRomCatalog {
    private data class AndroidRelease(val version: String, val api: Int, val year: String)

    private val releases = listOf(
        AndroidRelease("10", 29, "2019-09"),
        AndroidRelease("11", 30, "2020-09"),
        AndroidRelease("12", 31, "2021-10"),
        AndroidRelease("13", 33, "2022-08"),
        AndroidRelease("14", 34, "2023-10"),
        AndroidRelease("15", 35, "2024-10"),
        AndroidRelease("16", 36, "2025-06"),
        AndroidRelease("17", 37, "2026-08"),
    )

    private data class Distro(val id: String, val name: String, val description: String)

    private val distros = listOf(
        Distro("aosp", "AOSP", "原生 Android 开源项目镜像"),
        Distro("lineage", "LineageOS", "注重可定制与长期维护的 LineageOS 镜像"),
        Distro("pixelos", "PixelOS", "接近 Pixel 体验的 PixelOS 镜像"),
    )

    val entries: List<ROMImage> = releases.flatMap { release ->
        distros.map { distro ->
            ROMImage(
                id = "${distro.id}-${release.api}",
                displayName = "${distro.name} Android ${release.version}",
                androidVersion = release.version,
                apiLevel = release.api,
                description = "${distro.description} · Android ${release.version}（API ${release.api}）",
                downloadUrl = "",
                sha256 = "",
                sizeBytes = 0,
                supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
                has32BitSupport = true,
                releaseDate = release.year,
            )
        }
    }.sortedWith(compareByDescending<ROMImage> { it.apiLevel }.thenBy { it.displayName })
}

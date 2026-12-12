package com.dsh.mobile

import android.content.Context
import java.io.File

object TermuxInstaller {
    fun install(context: Context): File {
        val home = File(context.filesDir, "home").apply { mkdirs() }
        // 核心提速：直接访问由 Android 系统底层的 Linker 加载出的 so 文件路径
        val node = File(context.applicationInfo.nativeLibraryDir, "libnode.so")
        return node
    }
}

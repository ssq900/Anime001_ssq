package com.dsh.mobile

import android.content.Context
import java.io.File
import java.io.FileOutputStream

object TermuxInstaller {
    fun install(context: Context): File {
        val home = File(context.filesDir, "home").apply { mkdirs() }
        
        // 核心提速：直接读取系统解压好的 jniLibs (伪装成 libnode.so)
        val node = File(context.applicationInfo.nativeLibraryDir, "libnode.so")
        
        // 仅仅解压几KB的 JS 脚本
        val server = File(home, "server.js")
        if (!server.exists()) {
            context.assets.open("server.js").use { input ->
                FileOutputStream(server).use { output -> input.copyTo(output) }
            }
        }
        return node
    }
}

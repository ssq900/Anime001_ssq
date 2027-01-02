package com.hexadecinull.vineos.ui.viewmodel

import android.app.ActivityManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import androidx.lifecycle.ViewModel
import com.hexadecinull.vineos.BuildConfig
import com.hexadecinull.vineos.domain.VineVMManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

data class AboutInfoItem(val label: String, val value: String)
data class AboutInfoSection(val title: String, val items: List<AboutInfoItem>)

@HiltViewModel
class AboutViewModel @Inject constructor(@ApplicationContext private val context: Context, private val vmManager: VineVMManager) :
    ViewModel() {

    val sections: List<AboutInfoSection> = listOf(appSection(), hostOsSection(), deviceSection())

    private fun appSection() = AboutInfoSection(
        title = "VineOS",
        items = listOf(
            AboutInfoItem("版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"),
            AboutInfoItem("应用 ID", BuildConfig.APPLICATION_ID),
            AboutInfoItem("构建类型", "${BuildConfig.BUILD_TYPE}${if (BuildConfig.DEBUG) "，可调试" else ""}"),
        ),
    )

    private fun hostOsSection() = AboutInfoSection(
        title = "宿主 Android",
        items = listOf(
            AboutInfoItem("系统版本", "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）"),
            AboutInfoItem("安全补丁", Build.VERSION.SECURITY_PATCH ?: "未知"),
            AboutInfoItem("构建号", Build.DISPLAY),
            AboutInfoItem("指纹", Build.FINGERPRINT),
        ),
    )

    private fun deviceSection(): AboutInfoSection {
        val memInfo = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memInfo)
        val totalRamMb = memInfo.totalMem / (1024 * 1024)

        val metrics = Resources.getSystem().displayMetrics
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}"
        } else {
            "未知（需要 Android 12+）"
        }

        return AboutInfoSection(
            title = "设备信息",
            items = listOf(
                AboutInfoItem("型号", "${Build.MANUFACTURER} ${Build.MODEL}（${Build.DEVICE}）"),
                AboutInfoItem("处理器", soc),
                AboutInfoItem("主板 / 硬件", "${Build.BOARD} / ${Build.HARDWARE}"),
                AboutInfoItem("Bootloader", Build.BOOTLOADER),
                AboutInfoItem("CPU 核心数", Runtime.getRuntime().availableProcessors().toString()),
                AboutInfoItem("总内存", "$totalRamMb MB"),
                AboutInfoItem("屏幕", "${metrics.widthPixels}x${metrics.heightPixels} @ ${metrics.densityDpi}dpi"),
                AboutInfoItem("支持的 ABI", Build.SUPPORTED_ABIS.joinToString(", ")),
                AboutInfoItem("64 位 ABI", Build.SUPPORTED_64_BIT_ABIS.joinToString(", ").ifBlank { "无" }),
                AboutInfoItem("32 位 ABI", Build.SUPPORTED_32_BIT_ABIS.joinToString(", ").ifBlank { "无" }),
                AboutInfoItem("AArch32 执行", if (vmManager.hostSupports32bit) "原生" else "仅 QEMU"),
            ),
        )
    }
}

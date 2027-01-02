package com.hexadecinull.vineos.data.models

import kotlinx.serialization.Serializable

enum class DeviceKind(val key: String, val label: String, val description: String) {
    CAMERA("camera", "相机", "前后置摄像头画面"),
    MICROPHONE("microphone", "麦克风", "录音与语音输入"),
    GPS("gps", "GPS 定位", "位置信息与定位服务"),
    BLUETOOTH("bluetooth", "蓝牙", "蓝牙设备与文件传输"),
    WIFI("wifi", "Wi-Fi", "无线网络连接"),
    NFC("nfc", "NFC", "近场通信与刷卡模拟"),
    SENSORS("sensors", "传感器", "加速度计、陀螺仪等传感器"),
    USB("usb", "USB", "USB 设备与 OTG"),
    AUDIO_OUTPUT("audio_output", "音频输出", "扬声器与耳机输出"),
}

enum class DeviceMappingMode(val key: String, val label: String) {
    REAL("real", "真实"),
    VIRTUAL("virtual", "虚拟"),
    DISABLED("disabled", "禁用"),
}

@Serializable
data class VmSnapshot(
    val id: String,
    val instanceId: String,
    val name: String,
    val createdAt: Long,
    val note: String = "",
    val statusAtCapture: String = "STOPPED",
    val ramMb: Int = 1024,
    val cpuCores: Int = 0,
    val storageMb: Int = 4096,
    val isRooted: Boolean = false,
    val sizeBytes: Long = 0,
    val dataBackup: Boolean = false,
)

enum class RecoveryPackageType(val label: String) {
    OTA("OTA 更新包"),
    MAGISK("Magisk / Root 包"),
    PATCH("系统补丁"),
}

@Serializable
data class RecoveryPackage(
    val id: String,
    val instanceId: String,
    val name: String,
    val type: String,
    val filePath: String,
    val addedAt: Long,
    val status: String = "待刷入",
    val sizeBytes: Long = 0,
)

enum class ComponentType(val label: String) {
    APK("APK"),
    APEX("APEX"),
}

data class SystemComponent(val type: ComponentType, val relativePath: String, val sizeBytes: Long, val enabled: Boolean)

@Serializable
data class AdbConfig(val enabled: Boolean = false, val port: Int = 5555)

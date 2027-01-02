package com.hexadecinull.vineos.ui.screens

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.hexadecinull.vineos.BuildConfig
import com.hexadecinull.vineos.data.models.DeviceAbiDiagnostics
import com.hexadecinull.vineos.shizuku.CapabilityMatrix
import com.hexadecinull.vineos.shizuku.CapabilityState
import com.hexadecinull.vineos.shizuku.ShizukuStatus
import com.hexadecinull.vineos.ui.viewmodel.ProbeState

data class AppSettings(
    val dynamicColor: Boolean = true,
    val keepScreenOn: Boolean = true,
    val defaultRamMb: Int = 1024,
    val defaultStorageMb: Int = 4096,
    val defaultCpuCores: Int = 0,
    val showTechnicalInfo: Boolean = false,
    val allowRootInstances: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onAboutClick: () -> Unit,
    onShowOnboarding: () -> Unit,
    deviceDiagnostics: DeviceAbiDiagnostics,
    shizukuStatus: ShizukuStatus,
    onRequestShizukuPermission: () -> Unit,
    probeState: ProbeState,
    onRunProbe: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            LargeTopAppBar(
                title = { Text("设置") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                )
            )
        },
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            SettingsSection(title = "外观") {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SwitchSettingsItem(
                        icon = Icons.Outlined.Palette,
                        title = "Material You",
                        subtitle = "使用壁纸取色的动态配色",
                        checked = settings.dynamicColor,
                        onCheckedChange = { onSettingsChange(settings.copy(dynamicColor = it)) }
                    )
                }
            }

            SettingsSection(title = "虚拟机默认配置") {
                SliderSettingsItem(
                    icon = Icons.Outlined.Memory,
                    title = "默认内存",
                    subtitle = "${settings.defaultRamMb} MB",
                    value = settings.defaultRamMb.toFloat(),
                    valueRange = 512f..4096f,
                    steps = 6,  // 512, 768, 1024, 1536, 2048, 3072, 4096
                    onValueChange = { onSettingsChange(settings.copy(defaultRamMb = it.toInt())) }
                )
                SliderSettingsItem(
                    icon = Icons.Outlined.Storage,
                    title = "默认存储空间",
                    subtitle = "${settings.defaultStorageMb} MB",
                    value = settings.defaultStorageMb.toFloat(),
                    valueRange = 2048f..16384f,
                    steps = 6,  // 2048, 4096, 6144, ... 16384
                    onValueChange = { onSettingsChange(settings.copy(defaultStorageMb = it.toInt())) }
                )
                SliderSettingsItem(
                    icon = Icons.Outlined.DeveloperBoard,
                    title = "默认 CPU 核心",
                    subtitle = if (settings.defaultCpuCores == 0) "不限" else "${settings.defaultCpuCores} 核",
                    value = settings.defaultCpuCores.toFloat(),
                    valueRange = 0f..8f,
                    steps = 7,
                    onValueChange = { onSettingsChange(settings.copy(defaultCpuCores = it.toInt())) }
                )
                SwitchSettingsItem(
                    icon = Icons.Outlined.BrightnessHigh,
                    title = "保持屏幕常亮",
                    subtitle = "虚拟机运行时阻止屏幕休眠",
                    checked = settings.keepScreenOn,
                    onCheckedChange = { onSettingsChange(settings.copy(keepScreenOn = it)) }
                )
            }

            SettingsSection(title = "高级") {
                SwitchSettingsItem(
                    icon = Icons.Outlined.Code,
                    title = "显示技术信息",
                    subtitle = "在实例卡片上显示 ROM ID、内存与 CPU 配置",
                    checked = settings.showTechnicalInfo,
                    onCheckedChange = { onSettingsChange(settings.copy(showTechnicalInfo = it)) }
                )
                SwitchSettingsItem(
                    icon = Icons.Outlined.AdminPanelSettings,
                    title = "允许 Root 实例",
                    subtitle = "在虚拟机实例中启用 Magisk / Root（需要宿主具备 root 权限）",
                    checked = settings.allowRootInstances,
                    onCheckedChange = { onSettingsChange(settings.copy(allowRootInstances = it)) }
                )
            }

            SettingsSection(title = "设备与 ABI 诊断") {
                InfoSettingsItem(
                    icon = Icons.Outlined.DeveloperBoard,
                    title = "宿主运行环境",
                    subtitle = deviceDiagnostics.summary,
                )
                InfoSettingsItem(
                    icon = Icons.Outlined.Memory,
                    title = "推荐 Guest ABI",
                    subtitle = deviceDiagnostics.recommendedGuestAbi ?: run {
                        val abis = deviceDiagnostics.supportedAbis.joinToString(", ").ifEmpty { "未知 ABI" }
                        "未从 $abis 中检测到兼容的 Guest ABI"
                    },
                )
            }

            SettingsSection(title = "Shizuku") {
                ShizukuSettingsContent(
                    status = shizukuStatus,
                    onRequestPermission = onRequestShizukuPermission,
                    probeState = probeState,
                    onRunProbe = onRunProbe,
                )
            }

            SettingsSection(title = "帮助与关于") {
                NavigateSettingsItem(
                    icon = Icons.Outlined.MenuBook,
                    title = "新手引导",
                    subtitle = "重新查看基础使用步骤与 Shizuku 配置说明",
                    onClick = onShowOnboarding,
                )
                NavigateSettingsItem(
                    icon = Icons.Outlined.Info,
                    title = "关于 VineOS",
                    subtitle = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    onClick = onAboutClick,
                )
            }
        }
    }
}

@Composable
fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        content()
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
    }
}

@Composable
fun SwitchSettingsItem(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        leadingContent = {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        },
    )
}

@Composable
fun SliderSettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun InfoSettingsItem(icon: ImageVector, title: String, subtitle: String) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        leadingContent = {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    )
}

@Composable
fun NavigateSettingsItem(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        leadingContent = {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingContent = {
            Icon(
                Icons.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun ShizukuSettingsContent(status: ShizukuStatus, onRequestPermission: () -> Unit, probeState: ProbeState, onRunProbe: () -> Unit) {
    val (statusText, statusColor) = when {
        !status.isInstalled -> "未安装" to MaterialTheme.colorScheme.onSurfaceVariant
        !status.isRunning -> "已安装，但未运行" to MaterialTheme.colorScheme.onSurfaceVariant
        !status.isGranted -> "已运行，但尚未授权" to MaterialTheme.colorScheme.error
        else -> "已连接（uid ${status.serverUid}）" to MaterialTheme.colorScheme.primary
    }

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Outlined.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(modifier = Modifier.weight(1f)) {
                Text("Shizuku", style = MaterialTheme.typography.bodyLarge)
                Text(statusText, style = MaterialTheme.typography.bodySmall, color = statusColor)
            }
        }

        Spacer(Modifier.height(8.dp))

        when {
            !status.isInstalled -> Text(
                "请从 shizuku.rikka.app 安装 Shizuku，并通过 ADB、root 或无线调试启动",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            !status.isRunning -> Text(
                "请在 Shizuku 应用中启动服务（ADB Shell、root，或 Android 11+ 的开发者选项 → 无线调试）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            !status.isGranted -> FilledTonalButton(onClick = onRequestPermission) { Text("授予权限") }
            else -> {
                FilledTonalButton(onClick = onRunProbe, enabled = probeState !is ProbeState.Running) {
                    Text(if (probeState is ProbeState.Running) "正在探测…" else "运行能力探测")
                }
                when (probeState) {
                    is ProbeState.Done -> CapabilityMatrixContent(probeState.result)
                    is ProbeState.Failed -> {
                        Spacer(Modifier.height(6.dp))
                        Text(probeState.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    else -> {}
                }
            }
        }
    }
}

@Composable
private fun CapabilityMatrixContent(matrix: CapabilityMatrix) {
    Spacer(Modifier.height(6.dp))
    Text(
        matrix.summary,
        style = MaterialTheme.typography.bodySmall,
        color = if (matrix.containerReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        "uid ${matrix.uid} / euid ${matrix.euid} · ${matrix.selinuxContext} · ${matrix.kernelArch} · ABI ${matrix.abiList}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(6.dp))
    matrix.entries.forEach { (name, entry) ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(name, style = MaterialTheme.typography.labelSmall)
            Text(
                entry.label,
                style = MaterialTheme.typography.labelSmall,
                color = when {
                    entry.ok -> MaterialTheme.colorScheme.primary
                    entry.state == CapabilityState.PERMISSION_DENIED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

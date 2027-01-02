package com.hexadecinull.vineos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hexadecinull.vineos.data.models.AbiCompat
import com.hexadecinull.vineos.data.models.ROMDownloadState
import com.hexadecinull.vineos.ui.viewmodel.ROMDetailViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ROMDetailScreen(
    romId: String,
    onBack: () -> Unit,
    onCreateInstance: (String) -> Unit,
    modifier: Modifier = Modifier,
    vm: ROMDetailViewModel = hiltViewModel(),
) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val hostAbis = remember { AbiCompat.currentHostAbis() }
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(romId) { vm.load(romId) }
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            snackbarHostState.showSnackbar(it)
            vm.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(uiState.rom?.displayName ?: "ROM") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = modifier,
    ) { padding ->
        val rom = uiState.rom
        if (rom == null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(rom.description, style = MaterialTheme.typography.bodyLarge)

            DetailRow("Android 版本", rom.androidVersion)
            DetailRow("API 级别", rom.apiLevel.toString())
            DetailRow("大小", formatBytes(rom.sizeBytes))
            DetailRow("32 位应用支持", if (rom.has32BitSupport) "是" else "否")
            DetailRow("发布日期", rom.releaseDate)

            Column {
                Text("本设备可运行的 Guest ABI", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(8.dp))
                rom.supportedAbis.forEach { abi ->
                    val runMode = AbiCompat.hostCanRun(abi, hostAbis)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(abi, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            runModeLabel(runMode),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = when (runMode) {
                                AbiCompat.RunMode.NATIVE -> MaterialTheme.colorScheme.primary
                                AbiCompat.RunMode.QEMU -> MaterialTheme.colorScheme.tertiary
                                AbiCompat.RunMode.UNAVAILABLE -> MaterialTheme.colorScheme.error
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            val unavailable = uiState.runMode == AbiCompat.RunMode.UNAVAILABLE
            when {
                unavailable -> Text(
                    "此 ROM 与当前设备的 CPU 架构不兼容，无法创建实例。",
                    color = MaterialTheme.colorScheme.error,
                )
                rom.isDownloaded -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = vm::delete, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("删除")
                    }
                    Button(onClick = { onCreateInstance(rom.id) }, modifier = Modifier.weight(1f)) {
                        Text("创建实例")
                    }
                }
                uiState.progress?.state == ROMDownloadState.DOWNLOADING -> {
                    val pct = uiState.progress?.progressPercent ?: 0
                    LinearProgressIndicator(
                        progress = { uiState.progress?.progressFraction ?: 0f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("下载中，$pct%", style = MaterialTheme.typography.labelSmall)
                }
                rom.downloadUrl.isBlank() -> Text(
                    "该 ROM 尚未配置下载源，请从 ROM 页面右上角导入本地 system.img 或 ROM.zip 镜像。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> Button(onClick = vm::download, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("下载（${formatBytes(rom.sizeBytes)}）")
                }
            }
        }
    }
}

private fun runModeLabel(mode: AbiCompat.RunMode): String = when (mode) {
    AbiCompat.RunMode.NATIVE -> "原生"
    AbiCompat.RunMode.QEMU -> "QEMU 模拟"
    AbiCompat.RunMode.UNAVAILABLE -> "不兼容"
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_073_741_824L -> "%.1f GB".format(bytes / 1_073_741_824.0)
    bytes >= 1_048_576L -> "%.0f MB".format(bytes / 1_048_576.0)
    else -> "$bytes B"
}

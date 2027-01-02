package com.hexadecinull.vineos.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hexadecinull.vineos.data.models.RecoveryPackage
import com.hexadecinull.vineos.data.models.RecoveryPackageType
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.ui.viewmodel.RecoveryViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecoveryScreen(
    instanceId: String,
    onBack: () -> Unit,
    onOpenDisplay: (String) -> Unit,
    modifier: Modifier = Modifier,
    vm: RecoveryViewModel = hiltViewModel(),
) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::addPackage)
    }

    LaunchedEffect(instanceId) { vm.load(instanceId) }
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            snackbarHostState.showSnackbar(it)
            vm.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Recovery 刷机与 Root") },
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
        val instance = uiState.instance
        if (instance == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        val canBootRecovery = instance.status == VMStatus.STOPPED || instance.status == VMStatus.ERROR
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Root 状态", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (instance.isRooted) "已启用 Root 权限" else "未启用 Root 权限",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (instance.isRooted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Recovery 模式会向 Guest init 传入 androidboot.mode=recovery；刷机包保存在实例的 recovery 目录。" +
                            "刷入状态由 VineOS 记录，Magisk 包刷入后会启用实例 Root 标记；实际包写入依赖 Guest 内的 Recovery/init 支持。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = !uiState.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("添加刷机包")
                }
                OutlinedButton(
                    onClick = {
                        vm.bootRecovery(instance)
                        onOpenDisplay(instance.id)
                    },
                    enabled = canBootRecovery,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("进入 Recovery")
                }
            }
            if (!canBootRecovery) {
                Text(
                    text = "实例正在运行，请先停止实例后再进入 Recovery 模式。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text("刷机包队列（${uiState.packages.size}）", style = MaterialTheme.typography.titleMedium)
            if (uiState.packages.isEmpty()) {
                Text(
                    text = "尚未添加刷机包。支持 OTA 更新包、Magisk Root 包与系统补丁（.zip / .img）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                uiState.packages.forEach { pkg ->
                    RecoveryPackageCard(
                        pkg = pkg,
                        onApply = { vm.applyPackage(pkg) },
                        onRemove = { vm.removePackage(pkg) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RecoveryPackageCard(pkg: RecoveryPackage, onApply: () -> Unit, onRemove: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(pkg.name, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(
                text = "${typeLabel(pkg.type)} · ${formatFileSize(pkg.sizeBytes)} · ${pkg.status}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onApply, enabled = pkg.status != "已刷入") {
                    Text(if (pkg.status == "已刷入") "已刷入" else "刷入")
                }
                TextButton(onClick = onRemove) { Text("移除") }
            }
        }
    }
}

private fun typeLabel(type: String): String =
    runCatching { RecoveryPackageType.valueOf(type).label }.getOrDefault("系统补丁")

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

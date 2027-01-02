package com.hexadecinull.vineos.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.service.FloatingVmService
import com.hexadecinull.vineos.ui.components.displayName
import com.hexadecinull.vineos.ui.viewmodel.InstanceDetailViewModel
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstanceDetailScreen(
    instanceId: String,
    onBack: () -> Unit,
    onLaunch: (String) -> Unit,
    onDeleted: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenRecovery: (String) -> Unit = {},
    onOpenDeviceMapping: (String) -> Unit = {},
    onOpenSnapshots: (String) -> Unit = {},
    onOpenSystemTrim: (String) -> Unit = {},
    onOpenAdb: (String) -> Unit = {},
    vm: InstanceDetailViewModel = hiltViewModel(),
) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    var showDiagnostics by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var pendingFloatingId by remember { mutableStateOf<String?>(null) }
    val overlayPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val id = pendingFloatingId
        pendingFloatingId = null
        if (id != null && Settings.canDrawOverlays(context)) {
            FloatingVmService.start(context, id)
        }
    }
    val startFloating: (String) -> Unit = { id ->
        if (Settings.canDrawOverlays(context)) {
            FloatingVmService.start(context, id)
        } else {
            pendingFloatingId = id
            overlayPermissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            )
        }
    }

    LaunchedEffect(instanceId) { vm.load(instanceId) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(uiState.instance?.name ?: "实例") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        modifier = modifier,
    ) { padding ->
        val instance = uiState.instance
        if (instance == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(instance.iconEmoji, style = MaterialTheme.typography.displaySmall)
                Column {
                    Text(instance.androidVersionDisplay, style = MaterialTheme.typography.titleMedium)
                    Text(
                        instance.status.displayName(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            DetailRow("内存", "${instance.ramMb} MB")
            DetailRow("存储空间", "${instance.storageMb} MB")
            DetailRow("Root 权限", if (instance.isRooted) "已启用" else "未启用")
            DetailRow("创建时间", formatDate(instance.createdAt))
            DetailRow("上次使用", formatDate(instance.lastUsedAt))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (instance.status == VMStatus.STOPPED || instance.status == VMStatus.ERROR) {
                    Button(
                        onClick = {
                            vm.launch(instance)
                            onLaunch(instance.id)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("启动")
                    }
                } else {
                    OutlinedButton(onClick = { vm.stop(instance) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("停止")
                    }
                }
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    enabled = instance.status == VMStatus.STOPPED || instance.status == VMStatus.ERROR,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = "删除")
                }
            }

            when (instance.status) {
                VMStatus.RUNNING -> OutlinedButton(
                    onClick = { vm.pause(instance) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("暂停实例（SIGSTOP）")
                }
                VMStatus.PAUSED -> Button(
                    onClick = { vm.resume(instance) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("恢复运行（SIGCONT）")
                }
                else -> Unit
            }

            if (instance.status == VMStatus.RUNNING || instance.status == VMStatus.PAUSED) {
                OutlinedButton(
                    onClick = { startFloating(instance.id) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("悬浮窗运行（可自由拖动缩放）")
                }
            }

            Text("实例功能", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOpenRecovery(instance.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Recovery 刷机与 Root")
                }
                OutlinedButton(onClick = { onOpenDeviceMapping(instance.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("九项设备映射")
                }
                OutlinedButton(onClick = { onOpenSystemTrim(instance.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("系统组件精简（APK / APEX）")
                }
                OutlinedButton(onClick = { onOpenSnapshots(instance.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("快照保存与一键回滚")
                }
                OutlinedButton(onClick = { onOpenAdb(instance.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("ADB 直连调试")
                }
            }

            TextButton(onClick = {
                showDiagnostics = !showDiagnostics
                if (showDiagnostics) vm.refreshDiagnostics()
            }) {
                Text(if (showDiagnostics) "隐藏诊断" else "显示诊断")
            }

            if (showDiagnostics) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            uiState.diagnostics.ifBlank { "暂无诊断信息，请先启动实例。" },
                            modifier = Modifier.padding(12.dp),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }

    val dialogInstance = uiState.instance
    if (showDeleteConfirm && dialogInstance != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除“${dialogInstance.name}”？") },
            text = { Text("此操作会删除实例及其存储数据，且无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(dialogInstance)
                    showDeleteConfirm = false
                    onDeleted()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
            },
        )
    }
}

private fun formatDate(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.SIMPLIFIED_CHINESE).format(Date(timestamp))

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

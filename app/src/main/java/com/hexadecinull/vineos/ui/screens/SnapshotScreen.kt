package com.hexadecinull.vineos.ui.screens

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.data.models.VmSnapshot
import com.hexadecinull.vineos.ui.viewmodel.SnapshotViewModel
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnapshotScreen(instanceId: String, onBack: () -> Unit, modifier: Modifier = Modifier, vm: SnapshotViewModel = hiltViewModel()) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showRollbackConfirm by remember { mutableStateOf(false) }
    var snapshotName by remember { mutableStateOf("") }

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
                title = { Text("虚拟机快照") },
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
                    Text("运行现场", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "实例状态：${statusLabel(instance.status)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "快照会保存实例配置（内存、CPU、存储、Root）与 data 目录；恢复会覆盖当前 data 目录并还原配置。" +
                            "Guest rootfs 内部状态暂不包含在快照中。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (instance.status) {
                            VMStatus.RUNNING -> OutlinedButton(
                                onClick = { vm.pause(instance) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("暂停")
                            }
                            VMStatus.PAUSED -> Button(
                                onClick = { vm.resume(instance) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("恢复运行")
                            }
                            else -> Unit
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { showCreateDialog = true },
                    enabled = !uiState.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("创建快照")
                }
                OutlinedButton(
                    onClick = { showRollbackConfirm = true },
                    enabled = uiState.snapshots.isNotEmpty() && !uiState.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("异常一键回滚")
                }
            }

            Text("已保存快照（${uiState.snapshots.size}）", style = MaterialTheme.typography.titleMedium)
            if (uiState.snapshots.isEmpty()) {
                Text(
                    text = "暂无快照。运行前或运行中创建快照，可在实例异常时一键回滚到最近的保存点。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                uiState.snapshots.forEach { snapshot ->
                    SnapshotCard(
                        snapshot = snapshot,
                        onRestore = { vm.restoreSnapshot(snapshot) },
                        onDelete = { vm.deleteSnapshot(snapshot) },
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("创建快照") },
            text = {
                OutlinedTextField(
                    value = snapshotName,
                    onValueChange = { snapshotName = it },
                    label = { Text("快照名称（留空自动命名）") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.createSnapshot(snapshotName)
                    snapshotName = ""
                    showCreateDialog = false
                }) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("取消") }
            },
        )
    }

    if (showRollbackConfirm) {
        AlertDialog(
            onDismissRequest = { showRollbackConfirm = false },
            title = { Text("回滚到最近快照？") },
            text = { Text("将终止正在运行的实例（如有），并恢复最近一次快照的配置与 data 目录。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.rollbackLatest()
                    showRollbackConfirm = false
                }) { Text("一键回滚") }
            },
            dismissButton = {
                TextButton(onClick = { showRollbackConfirm = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SnapshotCard(snapshot: VmSnapshot, onRestore: () -> Unit, onDelete: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(snapshot.name, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(
                text = "${formatSnapshotDate(snapshot.createdAt)} · ${formatSnapshotSize(snapshot.sizeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (snapshot.note.isNotBlank()) {
                Text(
                    text = snapshot.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRestore) { Text("恢复") }
                TextButton(onClick = onDelete) { Text("删除") }
            }
        }
    }
}

private fun statusLabel(status: VMStatus): String = when (status) {
    VMStatus.STOPPED -> "已停止"
    VMStatus.BOOTING -> "启动中"
    VMStatus.RUNNING -> "运行中"
    VMStatus.PAUSED -> "已暂停"
    VMStatus.ERROR -> "异常"
}

private fun formatSnapshotDate(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.SIMPLIFIED_CHINESE).format(Date(timestamp))

private fun formatSnapshotSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

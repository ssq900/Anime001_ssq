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
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hexadecinull.vineos.data.models.DeviceKind
import com.hexadecinull.vineos.data.models.DeviceMappingMode
import com.hexadecinull.vineos.ui.viewmodel.DeviceMappingViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceMappingScreen(
    instanceId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    vm: DeviceMappingViewModel = hiltViewModel(),
) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(instanceId) { vm.load(instanceId) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("九项设备映射") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        modifier = modifier,
    ) { padding ->
        if (uiState.instance == null) {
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
            Text(
                text = "为实例的九项硬件选择映射方式：真实（透传宿主机硬件）、虚拟（由 VineOS 提供虚拟设备）或禁用。" +
                    "映射偏好会持久化到实例配置，实际透传能力取决于宿主机权限与 Guest 内核支持。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DeviceKind.entries.forEach { kind ->
                DeviceMappingCard(
                    kind = kind,
                    selected = uiState.mappings[kind] ?: DeviceMappingMode.VIRTUAL,
                    onSelect = { mode -> vm.setMode(kind, mode) },
                )
            }
        }
    }
}

@Composable
private fun DeviceMappingCard(kind: DeviceKind, selected: DeviceMappingMode, onSelect: (DeviceMappingMode) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(kind.label, style = MaterialTheme.typography.titleSmall)
            Text(
                text = kind.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DeviceMappingMode.entries.forEach { mode ->
                    FilterChip(
                        selected = selected == mode,
                        onClick = { onSelect(mode) },
                        label = { Text(mode.label) },
                    )
                }
            }
        }
    }
}

package com.hexadecinull.vineos.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Square
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.service.FloatingVmService
import com.hexadecinull.vineos.ui.viewmodel.VMDisplayViewModel

@Composable
fun VMDisplayScreen(instanceId: String, onBack: () -> Unit, modifier: Modifier = Modifier, vm: VMDisplayViewModel = hiltViewModel()) {
    DisposableEffect(instanceId) {
        vm.attach(instanceId)
        onDispose { vm.detach() }
    }

    val context = LocalContext.current
    val overlayPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(context)) {
            vm.detachSurfaceForFloating()
            FloatingVmService.start(context, instanceId)
            onBack()
        }
    }

    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        GuestSurface(
            onSurfaceReady = { surface -> vm.onSurfaceReady(surface) },
            onSurfaceDestroyed = { vm.onSurfaceDestroyed() },
            onTouch = { action, x, y -> vm.sendTouch(action, x, y) },
            modifier = Modifier.fillMaxSize(),
        )

        // Navigation bar overlay: back, home, recents
        NavBar(
            onBack = { vm.sendBack() },
            onHome = { vm.sendHome() },
            onRecents = { vm.sendRecents() },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp),
        )

        FilledTonalButton(
            onClick = {
                if (Settings.canDrawOverlays(context)) {
                    vm.detachSurfaceForFloating()
                    FloatingVmService.start(context, instanceId)
                    onBack()
                } else {
                    overlayPermissionLauncher.launch(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                    )
                }
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 12.dp),
        ) {
            Text("悬浮窗")
        }

        when {
            vm.isBooting -> FullScreenOverlay {
                Text(
                    text = "正在启动实例…",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
            }
            vm.status == VMStatus.ERROR -> FullScreenOverlay {
                Text(
                    text = "实例启动失败",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                )
                if (!vm.errorMessage.isNullOrBlank()) {
                    Text(
                        text = vm.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
                    )
                }
                Button(onClick = onBack) { Text("返回") }
            }
            vm.status == VMStatus.STOPPED -> FullScreenOverlay {
                Text(
                    text = "实例已停止",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                Button(onClick = onBack, modifier = Modifier.padding(top = 12.dp)) { Text("返回") }
            }
        }
    }
}

@Composable
private fun FullScreenOverlay(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.88f)),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            content()
        }
    }
}

@Composable
private fun GuestSurface(
    onSurfaceReady: (android.view.Surface) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTouch: (action: Int, x: Float, y: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        onSurfaceReady(holder.surface)
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        onSurfaceDestroyed()
                    }
                })
                setOnTouchListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> onTouch(0, event.x, event.y)
                        MotionEvent.ACTION_MOVE -> onTouch(1, event.x, event.y)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onTouch(2, event.x, event.y)
                    }
                    true
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun NavBar(onBack: () -> Unit, onHome: () -> Unit, onRecents: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FloatingActionButton(
            onClick = onBack,
            modifier = Modifier.size(44.dp),
            containerColor = Color.White.copy(alpha = 0.15f),
            contentColor = Color.White,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
        }
        Box(modifier = Modifier.size(16.dp))
        FloatingActionButton(
            onClick = onHome,
            modifier = Modifier.size(44.dp),
            containerColor = Color.White.copy(alpha = 0.15f),
            contentColor = Color.White,
        ) {
            Icon(Icons.Filled.Home, contentDescription = "主页")
        }
        Box(modifier = Modifier.size(16.dp))
        FloatingActionButton(
            onClick = onRecents,
            modifier = Modifier.size(44.dp),
            containerColor = Color.White.copy(alpha = 0.15f),
            contentColor = Color.White,
        ) {
            Icon(Icons.Filled.Square, contentDescription = "最近任务")
        }
    }
}

package com.localvm.app.ui.screens

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localvm.app.core.display.DisplayConnectionState
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel

/**
 * Phase 4 Real Guest Display Surface:
 * Connects to VM's loopback framebuffer, forwards touch & keyboard input,
 * supports rotation & fullscreen toggle, and handles disconnected/boot states honestly.
 */
@Composable
fun GuestDisplayScreen(
    vmId: String,
    viewModel: LocalVmViewModel,
    onBack: () -> Unit
) {
    val displayState by viewModel.guestDisplayState.collectAsStateWithLifecycle()
    var fullscreen by remember { mutableStateOf(false) }
    var rotatedLandscape by remember { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(vmId) {
        viewModel.attachGuestDisplay(vmId)
    }

    DisposableEffect(vmId) {
        onDispose { viewModel.detachGuestDisplay() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalVmColors.Canvas)
            .onPreviewKeyEvent { keyEvent ->
                val pressed = keyEvent.type == KeyEventType.KeyDown
                viewModel.sendGuestKey(keyEvent.nativeKeyEvent.keyCode, pressed)
                false
            }
    ) {
        if (!fullscreen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Guest Display · $vmId",
                        style = MaterialTheme.typography.titleMedium,
                        color = LocalVmColors.TextPrimary
                    )
                    Text(
                        text = "${displayState.connectionState.name} · ${displayState.rendererLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { rotatedLandscape = !rotatedLandscape }) {
                        Text(if (rotatedLandscape) "Portrait" else "Rotate")
                    }
                    OutlinedButton(onClick = { fullscreen = true }) {
                        Text("Full")
                    }
                    OutlinedButton(onClick = onBack) {
                        Text("Exit")
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(LocalVmColors.Surface)
                .onSizeChanged { canvasSize = it }
                .pointerInput(displayState.guestWidth, displayState.guestHeight, rotatedLandscape) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val (gx, gy) = mapTouchToGuest(
                            x = down.position.x,
                            y = down.position.y,
                            viewW = canvasSize.width.toFloat(),
                            viewH = canvasSize.height.toFloat(),
                            guestW = displayState.guestWidth,
                            guestH = displayState.guestHeight,
                            rotated = rotatedLandscape
                        )
                        viewModel.sendGuestPointer(gx, gy, true)
                        do {
                            val event = awaitPointerEvent()
                            val p = event.changes.firstOrNull()
                            if (p != null) {
                                val (mx, my) = mapTouchToGuest(
                                    x = p.position.x,
                                    y = p.position.y,
                                    viewW = canvasSize.width.toFloat(),
                                    viewH = canvasSize.height.toFloat(),
                                    guestW = displayState.guestWidth,
                                    guestH = displayState.guestHeight,
                                    rotated = rotatedLandscape
                                )
                                viewModel.sendGuestPointer(mx, my, p.pressed)
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val bmp = displayState.framebuffer
            if (displayState.connectionState == DisplayConnectionState.CONNECTED && bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Android Guest Framebuffer",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (displayState.connectionState == DisplayConnectionState.CONNECTING) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = LocalVmColors.BlueAccent)
                    Text(displayState.statusDetail, color = LocalVmColors.TextSecondary)
                }
            } else {
                SurfaceCard(
                    title = "Display Unavailable",
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = displayState.statusDetail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                    Button(onClick = { viewModel.attachGuestDisplay(vmId) }) {
                        Text("Retry Display Connection")
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            OutlinedButton(onClick = {
                viewModel.sendGuestKey(AndroidKeyEvent.KEYCODE_BACK, true)
                viewModel.sendGuestKey(AndroidKeyEvent.KEYCODE_BACK, false)
            }) {
                Text("Back")
            }
            OutlinedButton(onClick = {
                viewModel.sendGuestKey(AndroidKeyEvent.KEYCODE_HOME, true)
                viewModel.sendGuestKey(AndroidKeyEvent.KEYCODE_HOME, false)
            }) {
                Text("Home")
            }
            OutlinedButton(onClick = {
                viewModel.sendGuestKey(AndroidKeyEvent.KEYCODE_POWER, true)
                viewModel.sendGuestKey(AndroidKeyEvent.KEYCODE_POWER, false)
            }) {
                Text("Power")
            }
            if (fullscreen) {
                OutlinedButton(onClick = { fullscreen = false }) {
                    Text("Controls")
                }
            }
        }
    }
}

private fun mapTouchToGuest(
    x: Float,
    y: Float,
    viewW: Float,
    viewH: Float,
    guestW: Int,
    guestH: Int,
    rotated: Boolean
): Pair<Int, Int> {
    if (viewW <= 0f || viewH <= 0f) return 0 to 0
    val nx = (x / viewW).coerceIn(0f, 1f)
    val ny = (y / viewH).coerceIn(0f, 1f)
    return if (!rotated) {
        (nx * guestW).toInt() to (ny * guestH).toInt()
    } else {
        (ny * guestW).toInt() to ((1f - nx) * guestH).toInt()
    }
}

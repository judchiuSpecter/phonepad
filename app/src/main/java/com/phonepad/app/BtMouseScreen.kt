package com.phonepad.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private enum class MouseMode { TRACKPAD, AIR }

private const val MOUSE_PREFS = "phonepad_mouse_prefs"
private const val KEY_SENSITIVITY = "sensitivity"
private const val KEY_INVERT_X = "invert_x"
private const val KEY_INVERT_Y = "invert_y"

/**
 * Entry screen for Bluetooth mouse mode. Handles the API-level gate, runtime
 * permission requests (BLUETOOTH_CONNECT / BLUETOOTH_ADVERTISE on API 31+),
 * and the "profile unsupported" message, then defers to [MouseControlScreen]
 * once a [HidMouseController] exists and is in use.
 */
@Composable
fun BtMouseScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        UnsupportedScreen(
            message = "Bluetooth mouse mode needs Android 9 (API 28) or newer. This device is running an older version.",
            onBack = onBack,
        )
        return
    }

    val requiredPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            emptyArray()
        }
    }

    fun hasPermissions(): Boolean = requiredPermissions.all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    var granted by remember { mutableStateOf(hasPermissions()) }
    var deniedOnce by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = result.values.all { it }
        if (!granted) deniedOnce = true
    }

    if (!granted) {
        PermissionScreen(
            deniedOnce = deniedOnce,
            onRequest = {
                if (requiredPermissions.isEmpty()) {
                    granted = true
                } else {
                    launcher.launch(requiredPermissions)
                }
            },
            onBack = onBack,
        )
        return
    }

    // Separate, API-gated controller class — only ever constructed here, after
    // confirming API 28+ and (on 31+) permissions, so it never loads on phones
    // too old to support android.bluetooth.BluetoothHidDevice.
    val controller = remember { HidMouseController(context.applicationContext) }
    DisposableEffect(Unit) {
        controller.start()
        onDispose { controller.stop() }
    }

    if (controller.state == MouseLinkState.UNSUPPORTED) {
        UnsupportedScreen(
            message = controller.lastError
                ?: "This phone's Bluetooth hardware doesn't support the HID Device profile, so it can't act as a Bluetooth mouse.",
            onBack = onBack,
        )
        return
    }

    MouseControlScreen(controller = controller, onBack = onBack)
}

@Composable
private fun UnsupportedScreen(message: String, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(BgBrush), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Text("Bluetooth mouse unavailable", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(10.dp))
            Text(message, fontSize = 14.sp, color = Color.White.copy(alpha = 0.75f))
            Spacer(Modifier.height(20.dp))
            OutlinedButton(onClick = onBack) { Text("Back") }
        }
    }
}

@Composable
private fun PermissionScreen(deniedOnce: Boolean, onRequest: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(BgBrush), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Text("Bluetooth permission needed", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(10.dp))
            Text(
                "Mousey needs the Nearby devices permission to register itself as a " +
                    "Bluetooth mouse and connect to your PC/console.",
                fontSize = 14.sp,
                color = Color.White.copy(alpha = 0.75f),
            )
            if (deniedOnce) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Permission was denied. You may need to grant it from Settings → Apps → Mousey → Permissions.",
                    fontSize = 13.sp,
                    color = Color(0xFFEF9A9A),
                )
            }
            Spacer(Modifier.height(20.dp))
            Button(onClick = onRequest) { Text("Grant permission") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onBack) { Text("Back") }
        }
    }
}

@Composable
private fun MouseControlScreen(controller: HidMouseController, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(MOUSE_PREFS, Context.MODE_PRIVATE) }
    var mode by remember { mutableStateOf(MouseMode.TRACKPAD) }
    var sensitivity by remember { mutableFloatStateOf(prefs.getFloat(KEY_SENSITIVITY, 1f)) }
    // Defaults match the corrected sign mapping in AirMouseSensor; flipping either
    // toggle re-inverts that axis, for recalibrating per host if needed.
    var invertX by remember { mutableStateOf(prefs.getBoolean(KEY_INVERT_X, true)) }
    var invertY by remember { mutableStateOf(prefs.getBoolean(KEY_INVERT_Y, true)) }

    fun saveSensitivity(v: Float) {
        sensitivity = v
        prefs.edit().putFloat(KEY_SENSITIVITY, v).apply()
    }

    fun saveInvertX(v: Boolean) {
        invertX = v
        prefs.edit().putBoolean(KEY_INVERT_X, v).apply()
    }

    fun saveInvertY(v: Boolean) {
        invertY = v
        prefs.edit().putBoolean(KEY_INVERT_Y, v).apply()
    }

    Box(Modifier.fillMaxSize().background(BgBrush)) {
        when {
            controller.connectedDevice == null -> PairingScreen(controller, onBack)
            mode == MouseMode.TRACKPAD -> TrackpadSurface(controller, sensitivity)
            else -> AirMouseSurface(controller, sensitivity, invertX, invertY)
        }

        // --- Top bar: status + mode toggle + back, shown over either surface ---
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(color = Color.Black.copy(alpha = 0.5f), shape = RoundedCornerShape(50)) {
                Text(
                    statusText(controller),
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            if (controller.connectedDevice != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        mode = if (mode == MouseMode.TRACKPAD) MouseMode.AIR else MouseMode.TRACKPAD
                    }) {
                        Text(if (mode == MouseMode.TRACKPAD) "Switch to air mouse" else "Switch to trackpad")
                    }
                    TextButton(onClick = onBack) { Text("Back", color = Color.White) }
                }
            } else {
                TextButton(onClick = onBack) { Text("Back", color = Color.White) }
            }
        }

        // --- Sensitivity slider, persisted ---
        if (controller.connectedDevice != null) {
            Surface(
                color = Color.Black.copy(alpha = 0.55f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Sensitivity", color = Color.White, fontSize = 13.sp)
                    Spacer(Modifier.width(10.dp))
                    Slider(
                        value = sensitivity,
                        onValueChange = { saveSensitivity(it) },
                        valueRange = 0.2f..3f,
                        modifier = Modifier.width(200.dp),
                    )
                    Text(
                        String.format("%.1fx", sensitivity),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 12.sp,
                    )
                }
            }
        }

        // --- Air mouse calibration: invert toggles, persisted per host ---
        if (controller.connectedDevice != null && mode == MouseMode.AIR) {
            Surface(
                color = Color.Black.copy(alpha = 0.55f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 56.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Invert X", color = Color.White, fontSize = 12.sp)
                        Spacer(Modifier.width(6.dp))
                        Switch(checked = invertX, onCheckedChange = { saveInvertX(it) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Invert Y", color = Color.White, fontSize = 12.sp)
                        Spacer(Modifier.width(6.dp))
                        Switch(checked = invertY, onCheckedChange = { saveInvertY(it) })
                    }
                }
            }
        }
    }
}

private fun statusText(controller: HidMouseController): String = when (controller.state) {
    MouseLinkState.REGISTERING -> "Registering HID profile…"
    MouseLinkState.REGISTERED -> "Ready — not connected"
    MouseLinkState.CONNECTING -> "Connecting…"
    MouseLinkState.CONNECTED -> "Connected → ${controller.connectedDevice?.name ?: controller.connectedDevice?.address}"
    MouseLinkState.ERROR -> "Error: ${controller.lastError ?: "unknown"}"
    MouseLinkState.UNSUPPORTED -> "Unsupported"
    MouseLinkState.IDLE -> "Idle"
}

/** Shown until a host is connected: make-discoverable guidance + bonded hosts to reconnect to. */
@Composable
private fun PairingScreen(controller: HidMouseController, onBack: () -> Unit) {
    val context = LocalContext.current
    var bonded by remember { mutableStateOf(controller.bondedHosts()) }

    LaunchedEffect(controller.state) {
        bonded = controller.bondedHosts()
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp),
        ) {
            Text("Pair with your PC / console", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(10.dp))
            Text(
                "1. Open Bluetooth settings on the host and \"Add device\".\n" +
                    "2. The host should see this phone as \"Mousey Mouse\" — select it to pair.\n" +
                    "3. If this phone isn't visible, open Android Settings → " +
                    "Connected devices → Bluetooth and make this phone discoverable.\n" +
                    "4. Already paired before? Tap a saved device below to reconnect.",
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.75f),
            )
            Spacer(Modifier.height(16.dp))
            if (bonded.isEmpty()) {
                Text("No previously paired devices found yet.", fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (device in bonded) {
                        OutlinedButton(onClick = { controller.connectTo(device) }, modifier = Modifier.width(300.dp)) {
                            @Suppress("MissingPermission")
                            Text(device.name ?: device.address)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = {
                try {
                    val intent = android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    intent.putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
                    intent.flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    context.startActivity(intent)
                } catch (_: Exception) {
                }
            }) { Text("Make this phone discoverable") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onBack) { Text("Back") }
        }
    }
}

@Composable
private fun TrackpadSurface(controller: HidMouseController, sensitivity: Float) {
    val controllerState = rememberUpdatedState(controller)
    val sensitivityState = rememberUpdatedState(sensitivity)

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth().fillMaxHeight(0.82f)
                .padding(16.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        var lastSingle: androidx.compose.ui.geometry.Offset? = null
                        var lastTwoFinger: androidx.compose.ui.geometry.Offset? = null
                        var moved = false
                        var hadTwoFingers = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val downCount = event.changes.count { it.pressed }

                            if (downCount == 0) {
                                val wasSingleTap = !moved && !hadTwoFingers && lastSingle != null
                                val wasTwoFingerTap = !moved && hadTwoFingers
                                if (wasSingleTap) {
                                    tapClick(controllerState.value, MouseButtons.LEFT)
                                } else if (wasTwoFingerTap) {
                                    tapClick(controllerState.value, MouseButtons.RIGHT)
                                }
                                lastSingle = null
                                lastTwoFinger = null
                                moved = false
                                hadTwoFingers = false
                                continue
                            }

                            if (downCount >= 2) {
                                hadTwoFingers = true
                                val avg = average(event.changes.filter { it.pressed }.map { it.position })
                                val prev = lastTwoFinger
                                if (prev != null) {
                                    val dy = avg.y - prev.y
                                    if (abs(dy) > 0.5f) {
                                        moved = true
                                        val wheel = (-dy * 0.08f * sensitivityState.value)
                                        controllerState.value.move(0, 0, 0, wheel.roundToInt().coerceIn(-10, 10))
                                    }
                                }
                                lastTwoFinger = avg
                                lastSingle = null
                            } else {
                                val pos = event.changes.first { it.pressed }.position
                                val prev = lastSingle
                                if (prev != null) {
                                    val dx = pos.x - prev.x
                                    val dy = pos.y - prev.y
                                    if (abs(dx) > 0.5f || abs(dy) > 0.5f) {
                                        moved = true
                                        val (ax, ay) = accelerate(dx, dy, sensitivityState.value)
                                        controllerState.value.move(ax, ay, 0)
                                    }
                                }
                                lastSingle = pos
                                lastTwoFinger = null
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Drag = move · Tap = left click\nTwo-finger tap = right click · Two-finger drag = scroll",
                color = Color.White.copy(alpha = 0.35f),
                fontSize = 13.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }

        Row(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 16.dp, vertical = 4.dp)) {
            MouseButtonArea("Left", Modifier.weight(1f), controller, MouseButtons.LEFT)
            Spacer(Modifier.width(8.dp))
            MouseButtonArea("Right", Modifier.weight(1f), controller, MouseButtons.RIGHT)
        }
    }
}

@Composable
private fun MouseButtonArea(label: String, modifier: Modifier, controller: HidMouseController, bit: Int) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(14.dp))
            .background(if (pressed) Accent.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.1f))
            .border(1.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .pointerInput(bit) {
                detectTapGestures(onPress = {
                    pressed = true
                    controller.move(0, 0, bit)
                    try {
                        awaitRelease()
                    } finally {
                        pressed = false
                        controller.move(0, 0, 0)
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun tapClick(controller: HidMouseController, bit: Int) {
    controller.move(0, 0, bit)
    controller.move(0, 0, 0)
}

private fun average(points: List<androidx.compose.ui.geometry.Offset>): androidx.compose.ui.geometry.Offset {
    var x = 0f; var y = 0f
    for (p in points) { x += p.x; y += p.y }
    val n = points.size.coerceAtLeast(1)
    return androidx.compose.ui.geometry.Offset(x / n, y / n)
}

/** Simple acceleration curve: faster drags move the cursor disproportionately further. */
private fun accelerate(dx: Float, dy: Float, sensitivity: Float): Pair<Int, Int> {
    val mag = sqrt(dx * dx + dy * dy)
    val accel = 1f + (mag / 18f).coerceIn(0f, 3f)
    val scale = 0.6f * sensitivity * accel
    return Pair((dx * scale).roundToInt(), (dy * scale).roundToInt())
}

@Composable
private fun AirMouseSurface(controller: HidMouseController, sensitivity: Float, invertX: Boolean, invertY: Boolean) {
    val controllerState = rememberUpdatedState(controller)
    var frozen by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf(true) }
    val context = LocalContext.current

    val sensor = remember {
        AirMouseSensor(context) { dx, dy ->
            controllerState.value.move(dx.roundToInt(), dy.roundToInt(), 0)
        }
    }

    DisposableEffect(Unit) {
        available = sensor.start()
        onDispose { sensor.stop() }
    }

    sensor.sensitivity = sensitivity
    sensor.frozen = frozen
    sensor.invertX = invertX
    sensor.invertY = invertY

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (!available) {
            Text(
                "This phone is missing a gyroscope or accelerometer needed for air mouse mode.",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 14.sp,
                modifier = Modifier.padding(32.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Point the phone like a laser pointer to move the cursor.",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 13.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(110.dp)
                            .clip(CircleShape)
                            .background(if (frozen) Accent.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.1f))
                            .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                            .pointerInput(Unit) {
                                detectTapGestures(onPress = {
                                    frozen = true
                                    try {
                                        awaitRelease()
                                    } finally {
                                        frozen = false
                                    }
                                })
                            },
                        contentAlignment = Alignment.Center,
                    ) { Text("Hold to\nfreeze", color = Color.White, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }

                    Box(
                        Modifier.size(110.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.1f))
                            .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                            .pointerInput(Unit) {
                                detectTapGestures(onTap = { sensor.recenter() })
                            },
                        contentAlignment = Alignment.Center,
                    ) { Text("Recenter", color = Color.White, fontSize = 13.sp) }
                }
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MouseButtonArea("Left", Modifier.width(120.dp), controller, MouseButtons.LEFT)
                    MouseButtonArea("Right", Modifier.width(120.dp), controller, MouseButtons.RIGHT)
                }
            }
        }
    }
}


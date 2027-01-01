package com.phonepad.app

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal val Accent = Color(0xFF26A69A)
internal val BgBrush = Brush.linearGradient(
    listOf(Color(0xFF0F172A), Color(0xFF1E293B), Color(0xFF0B1220))
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent)) {
                MouseyApp()
            }
        }
    }
}

private enum class Screen { CONNECT, CONTROLLER, BT_MOUSE }

@Composable
private fun MouseyApp() {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("phonepad_prefs", Context.MODE_PRIVATE)
    }
    var screen by remember { mutableStateOf(Screen.CONNECT) }
    var host by remember { mutableStateOf(prefs.getString("host", "") ?: "") }
    var portText by remember {
        mutableStateOf(prefs.getInt("port", UdpPadSender.DEFAULT_PORT).toString())
    }
    var offline by remember { mutableStateOf(false) }
    var connectError by remember { mutableStateOf<String?>(null) }
    var placed by remember { mutableStateOf(LayoutStore.load(context)) }
    val pad = remember { PadStateHolder() }

    fun savePlaced(newPlaced: List<PlacedControl>) {
        placed = newPlaced
        LayoutStore.save(context, newPlaced)
    }

    if (screen == Screen.CONNECT) {
        ConnectScreen(
            host = host,
            onHostChange = { host = it; connectError = null },
            portText = portText,
            onPortChange = { portText = it; connectError = null },
            error = connectError,
            onConnect = {
                val port = portText.toIntOrNull()
                when {
                    host.isBlank() -> connectError = "Enter the PC's IP address (shown by the receiver)."
                    port == null || port !in 1..65535 -> connectError = "Port must be a number between 1 and 65535."
                    else -> {
                        prefs.edit()
                            .putString("host", host.trim())
                            .putInt("port", port)
                            .apply()
                        host = host.trim()
                        offline = false
                        pad.resetAll()
                        screen = Screen.CONTROLLER
                    }
                }
            },
            onOffline = {
                offline = true
                pad.resetAll()
                screen = Screen.CONTROLLER
            },
            onBtMouse = { screen = Screen.BT_MOUSE },
        )
    } else if (screen == Screen.BT_MOUSE) {
        BtMouseScreen(onBack = { screen = Screen.CONNECT })
    } else {
        ControllerScreen(
            placed = placed,
            onPlacedChange = { savePlaced(it) },
            pad = pad,
            host = host.trim(),
            port = portText.toIntOrNull() ?: UdpPadSender.DEFAULT_PORT,
            offline = offline,
            onDisconnect = {
                pad.resetAll()
                screen = Screen.CONNECT
            },
        )
    }
}

@Composable
private fun ConnectScreen(
    host: String,
    onHostChange: (String) -> Unit,
    portText: String,
    onPortChange: (String) -> Unit,
    error: String?,
    onConnect: () -> Unit,
    onOffline: () -> Unit,
    onBtMouse: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(BgBrush),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Mousey", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(4.dp))
            Text(
                "Turn this phone into an Xbox-style gamepad over WiFi",
                fontSize = 14.sp,
                color = Color.White.copy(alpha = 0.7f),
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = host,
                onValueChange = onHostChange,
                label = { Text("PC IP address") },
                placeholder = { Text("192.168.1.50") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                modifier = Modifier.width(360.dp),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = portText,
                onValueChange = onPortChange,
                label = { Text("UDP port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(360.dp),
            )
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(error, color = Color(0xFFEF9A9A), fontSize = 13.sp)
            }
            Spacer(Modifier.height(14.dp))
            Button(onClick = onConnect, modifier = Modifier.width(360.dp).height(50.dp)) {
                Text("Connect", fontSize = 16.sp)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onOffline, modifier = Modifier.width(360.dp).height(44.dp)) {
                Text("Open controller only (offline demo)")
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "— or —",
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.4f),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onBtMouse, modifier = Modifier.width(360.dp).height(50.dp)) {
                Text("Bluetooth mouse")
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "1. On the PC run:  python3 phonepad_receiver.py\n" +
                    "2. Phone and PC on the same WiFi network\n" +
                    "3. Enter the PC IP shown by the receiver, then Connect",
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.55f),
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun ControllerScreen(
    placed: List<PlacedControl>,
    onPlacedChange: (List<PlacedControl>) -> Unit,
    pad: PadStateHolder,
    host: String,
    port: Int,
    offline: Boolean,
    onDisconnect: () -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    val selectedId = remember { mutableStateOf<String?>(null) }
    var linkStatus by remember { mutableStateOf(if (offline) "Offline demo" else "Connecting…") }
    val currentPlaced by rememberUpdatedState(placed)
    val currentOnPlacedChange by rememberUpdatedState(onPlacedChange)
    val context = LocalContext.current

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            LayoutStore.exportToUri(context, uri, currentPlaced)
            Toast.makeText(context, "Layout exported", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val imported = LayoutStore.importFromUri(context, uri)
            if (imported != null) {
                currentOnPlacedChange(imported)
                Toast.makeText(context, "Layout imported", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Import failed: not a Mousey layout file", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(host, port, offline) {
        if (offline) {
            linkStatus = "Offline demo — nothing is sent"
            return@LaunchedEffect
        }
        var sender: UdpPadSender? = null
        try {
            linkStatus = "Connecting to $host:$port…"
            sender = withContext(Dispatchers.IO) { UdpPadSender(context, host, port) }
            val s = sender
            coroutineScope {
                // Mirror the sender's live status (connecting/connected/retrying) into the readout.
                launch { snapshotFlow { s.status }.collect { linkStatus = it } }
                withContext(Dispatchers.IO) {
                    while (isActive) {
                        s.send(pad.snapshot())
                        delay(16) // ~60 Hz heartbeat / state stream
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Should be rare: UdpPadSender already retries/backs off internally and surfaces
            // failures via its own `status`. This is a last-resort guard so the loop can't
            // silently die without the UI reflecting it.
            linkStatus = "Error: ${e.message}"
        } finally {
            sender?.close()
        }
    }

    DisposableEffect(Unit) {
        onDispose { pad.resetAll() }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(BgBrush)) {
        val density = LocalDensity.current
        val containerWPx = with(density) { maxWidth.toPx() }
        val containerHPx = with(density) { maxHeight.toPx() }

        // --- Controls ---
        for (item in placed) {
            key(item.def.id) {
                val wDp = item.widthDp
                val hDp = item.heightDp
                val editDragModifier = if (editing) {
                    Modifier.pointerInput(item.def.id, containerWPx.toInt()) {
                        detectDragGestures(
                            onDragStart = { selectedId.value = item.def.id },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (containerWPx > 0f && containerHPx > 0f) {
                                    val updated = currentPlaced.map { p ->
                                        if (p.def.id == item.def.id) {
                                            p.copy(
                                                x = (p.x + dragAmount.x / containerWPx).coerceIn(0.02f, 0.98f),
                                                y = (p.y + dragAmount.y / containerHPx).coerceIn(0.03f, 0.97f),
                                            )
                                        } else p
                                    }
                                    currentOnPlacedChange(updated)
                                }
                            },
                        )
                    }
                } else Modifier

                Box(
                    Modifier
                        .offset(
                            x = maxWidth * item.x - wDp.dp * 0.5f,
                            y = maxHeight * item.y - hDp.dp * 0.5f,
                        )
                        .size(width = wDp.dp, height = hDp.dp)
                        .then(editDragModifier)
                        .then(
                            if (editing) {
                                val selected = selectedId.value == item.def.id
                                Modifier.border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) Accent else Color.White.copy(alpha = 0.25f),
                                    shape = RoundedCornerShape(12.dp),
                                )
                            } else Modifier
                        ),
                ) {
                    when (item.def.kind) {
                        ControlKind.STICK -> StickControl(item, pad, editing)
                        ControlKind.FACE -> FaceButtonControl(item, pad, editing)
                        ControlKind.DPAD -> DpadControl(item, pad, editing)
                        ControlKind.TRIGGER -> TriggerControl(item, pad, editing)
                        ControlKind.BUMPER, ControlKind.SMALL -> PillButtonControl(item, pad, editing)
                    }
                }
            }
        }

        // --- Top bar ---
        Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(color = Color.Black.copy(alpha = 0.45f), shape = RoundedCornerShape(50)) {
                    Text(
                        linkStatus,
                        color = when {
                            linkStatus.startsWith("Error") -> Color(0xFFEF9A9A)
                            linkStatus.startsWith("Reconnecting") -> Color(0xFFFFCC80)
                            else -> Color.White.copy(alpha = 0.85f)
                        },
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
                if (editing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            onPlacedChange(LayoutDefaults.placed())
                            selectedId.value = null
                        }) { Text("Reset") }
                        OutlinedButton(onClick = {
                            exportLauncher.launch(LayoutStore.FILE_NAME)
                        }) { Text("Export") }
                        OutlinedButton(onClick = {
                            importLauncher.launch(arrayOf("application/json"))
                        }) { Text("Import") }
                        Button(onClick = {
                            pad.resetAll()
                            selectedId.value = null
                            editing = false
                        }) { Text("Done") }
                    }
                }
            }
            Row(
                Modifier.align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!editing) {
                    TextButton(onClick = {
                        pad.resetAll()
                        selectedId.value = null
                        editing = true
                    }) {
                        Text("Edit", color = Color.White.copy(alpha = 0.85f))
                    }
                }
                TextButton(onClick = onDisconnect) {
                    Text("Disconnect", color = Color.White.copy(alpha = 0.85f))
                }
            }
        }

        // --- Debug readout ---
        if (!editing) {
            Text(
                String.format(
                    "L %.2f,%.2f  R %.2f,%.2f  LT %d  RT %d  BTN %04X",
                    pad.lx, pad.ly, pad.rx, pad.ry, pad.lt, pad.rt, pad.buttons,
                ),
                color = Color.White.copy(alpha = 0.45f),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
            )
        }

        // --- Edit-mode size panel ---
        if (editing) {
            val selected = placed.firstOrNull { it.def.id == selectedId.value }
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (selected == null) "Drag a control to move it"
                        else "${selected.def.label} size",
                        color = Color.White,
                        fontSize = 13.sp,
                    )
                    if (selected != null) {
                        Spacer(Modifier.width(12.dp))
                        Slider(
                            value = selected.sizeScale,
                            onValueChange = { v ->
                                onPlacedChange(placed.map { p ->
                                    if (p.def.id == selected.def.id) p.copy(sizeScale = v.coerceIn(0.6f, 1.8f)) else p
                                })
                            },
                            valueRange = 0.6f..1.8f,
                            modifier = Modifier.width(180.dp),
                        )
                        Text(
                            "${(selected.sizeScale * 100).roundToInt()}%",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StickControl(item: PlacedControl, pad: PadStateHolder, editing: Boolean) {
    var knobOffset by remember(item.def.id) { mutableStateOf(Offset.Zero) }
    val isLeft = item.def.id == "leftStick"

    fun setAxis(x: Float, y: Float) {
        if (isLeft) { pad.lx = x; pad.ly = y } else { pad.rx = x; pad.ry = y }
    }

    val playModifier = if (!editing) {
        Modifier.pointerInput(item.def.id) {
            awaitPointerEventScope {
                var activeId: PointerId? = null
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    for (change in event.changes) {
                        if (activeId == null && change.changedToDown()) {
                            activeId = change.id
                            updateStick(change.position, size.width.toFloat(), size.height.toFloat()) { x, y, off ->
                                knobOffset = off; setAxis(x, y)
                            }
                        } else if (change.id == activeId) {
                            if (change.changedToUp()) {
                                activeId = null
                                knobOffset = Offset.Zero
                                setAxis(0f, 0f)
                            } else if (change.pressed) {
                                updateStick(change.position, size.width.toFloat(), size.height.toFloat()) { x, y, off ->
                                    knobOffset = off; setAxis(x, y)
                                }
                            }
                        }
                    }
                }
            }
        }
    } else Modifier

    Box(
        Modifier.fillMaxSize().clip(CircleShape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(2.dp, Color.White.copy(alpha = 0.3f), CircleShape)
            .then(playModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.45f)
                .fillMaxHeight(0.45f)
                .offset { IntOffset(knobOffset.x.roundToInt(), knobOffset.y.roundToInt()) }
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.28f))
                .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(item.def.label, color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

private fun updateStick(
    pos: Offset,
    widthPx: Float,
    heightPx: Float,
    onUpdate: (Float, Float, Offset) -> Unit,
) {
    val cx = widthPx / 2f
    val cy = heightPx / 2f
    var dx = pos.x - cx
    var dy = pos.y - cy
    val travel = min(widthPx, heightPx) / 2f * 0.55f
    val mag = sqrt(dx * dx + dy * dy)
    if (mag > travel && mag > 0f) {
        dx *= travel / mag
        dy *= travel / mag
    }
    var nx = if (travel > 0f) dx / travel else 0f
    var ny = if (travel > 0f) dy / travel else 0f
    // Deadzone so resting thumbs don't drift.
    val nmag = sqrt(nx * nx + ny * ny)
    if (nmag < 0.12f) {
        nx = 0f; ny = 0f
    }
    onUpdate(nx.coerceIn(-1f, 1f), ny.coerceIn(-1f, 1f), Offset(dx, dy))
}

private fun faceColor(id: String): Color = when (id) {
    "btnA" -> Color(0xFF43A047)
    "btnB" -> Color(0xFFE53935)
    "btnX" -> Color(0xFF1E88E5)
    "btnY" -> Color(0xFFFBC02D)
    else -> Accent
}

@Composable
private fun FaceButtonControl(item: PlacedControl, pad: PadStateHolder, editing: Boolean) {
    var pressed by remember(item.def.id) { mutableStateOf(false) }
    val view = LocalView.current
    val bit = item.def.buttonBit ?: Btn.A
    val color = faceColor(item.def.id)

    val playModifier = if (!editing) {
        Modifier.pointerInput(item.def.id) {
            detectTapGestures(onPress = {
                pressed = true
                pad.setButton(bit, true)
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                try {
                    awaitRelease()
                } finally {
                    pressed = false
                    pad.setButton(bit, false)
                }
            })
        }
    } else Modifier

    Box(
        Modifier.fillMaxSize().clip(CircleShape)
            .background(if (pressed) color else color.copy(alpha = 0.35f))
            .border(1.dp, color.copy(alpha = 0.8f), CircleShape)
            .then(playModifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            item.def.label,
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun PillButtonControl(item: PlacedControl, pad: PadStateHolder, editing: Boolean) {
    var pressed by remember(item.def.id) { mutableStateOf(false) }
    val view = LocalView.current
    val bit = item.def.buttonBit ?: Btn.BACK

    val playModifier = if (!editing) {
        Modifier.pointerInput(item.def.id) {
            detectTapGestures(onPress = {
                pressed = true
                pad.setButton(bit, true)
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                try {
                    awaitRelease()
                } finally {
                    pressed = false
                    pad.setButton(bit, false)
                }
            })
        }
    } else Modifier

    Box(
        Modifier.fillMaxSize().clip(RoundedCornerShape(50))
            .background(if (pressed) Accent.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.14f))
            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
            .then(playModifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            item.def.label,
            color = Color.White,
            fontSize = if (item.def.kind == ControlKind.SMALL) 11.sp else 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun TriggerControl(item: PlacedControl, pad: PadStateHolder, editing: Boolean) {
    var pressed by remember(item.def.id) { mutableStateOf(false) }
    val view = LocalView.current
    val isLeft = item.def.id == "btnLT"

    val playModifier = if (!editing) {
        Modifier.pointerInput(item.def.id) {
            detectTapGestures(onPress = {
                pressed = true
                pad.setTrigger(isLeft, 255)
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                try {
                    awaitRelease()
                } finally {
                    pressed = false
                    pad.setTrigger(isLeft, 0)
                }
            })
        }
    } else Modifier

    Box(
        Modifier.fillMaxSize().clip(RoundedCornerShape(50))
            .background(if (pressed) Color(0xFFFB8C00).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.12f))
            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
            .then(playModifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(item.def.label, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DpadControl(item: PlacedControl, pad: PadStateHolder, editing: Boolean) {
    var dirBit by remember(item.def.id) { mutableStateOf<Int?>(null) }

    val playModifier = if (!editing) {
        Modifier.pointerInput(item.def.id) {
            awaitPointerEventScope {
                var activeId: PointerId? = null
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    for (change in event.changes) {
                        if (activeId == null && change.changedToDown()) {
                            activeId = change.id
                            dirBit = dpadDirection(change.position, size.width.toFloat(), size.height.toFloat())
                            pad.setDpad(dirBit)
                        } else if (change.id == activeId) {
                            if (change.changedToUp()) {
                                activeId = null
                                dirBit = null
                                pad.setDpad(null)
                            } else if (change.pressed) {
                                dirBit = dpadDirection(change.position, size.width.toFloat(), size.height.toFloat())
                                pad.setDpad(dirBit)
                            }
                        }
                    }
                }
            }
        }
    } else Modifier

    fun armColor(bit: Int) = if (dirBit == bit) Accent.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.16f)

    Box(Modifier.fillMaxSize().then(playModifier)) {
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth(0.38f).fillMaxHeight(0.5f)
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .background(armColor(Btn.DPAD_UP)),
            contentAlignment = Alignment.Center,
        ) { Text("▲", color = Color.White, fontSize = 15.sp) }
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth(0.38f).fillMaxHeight(0.5f)
                .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                .background(armColor(Btn.DPAD_DOWN)),
            contentAlignment = Alignment.Center,
        ) { Text("▼", color = Color.White, fontSize = 15.sp) }
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxHeight(0.38f).fillMaxWidth(0.5f)
                .clip(RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp))
                .background(armColor(Btn.DPAD_LEFT)),
            contentAlignment = Alignment.Center,
        ) { Text("◀", color = Color.White, fontSize = 15.sp) }
        Box(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight(0.38f).fillMaxWidth(0.5f)
                .clip(RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp))
                .background(armColor(Btn.DPAD_RIGHT)),
            contentAlignment = Alignment.Center,
        ) { Text("▶", color = Color.White, fontSize = 15.sp) }
        Box(
            Modifier.align(Alignment.Center).fillMaxWidth(0.38f).fillMaxHeight(0.38f)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.22f)),
        )
    }
}

private fun dpadDirection(pos: Offset, widthPx: Float, heightPx: Float): Int? {
    val dx = (pos.x - widthPx / 2f) / max(widthPx / 2f, 1f)
    val dy = (pos.y - heightPx / 2f) / max(heightPx / 2f, 1f)
    if (max(abs(dx), abs(dy)) < 0.18f) return null
    return if (abs(dx) > abs(dy)) {
        if (dx < 0) Btn.DPAD_LEFT else Btn.DPAD_RIGHT
    } else {
        if (dy < 0) Btn.DPAD_UP else Btn.DPAD_DOWN
    }
}

package com.phonepad.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executor

enum class MouseLinkState { UNSUPPORTED, IDLE, REGISTERING, REGISTERED, CONNECTING, CONNECTED, ERROR }

object MouseButtons {
    const val LEFT = 1 shl 0
    const val RIGHT = 1 shl 1
    const val MIDDLE = 1 shl 2
}

/**
 * Wraps the Bluetooth HID Device profile (API 28+) so this phone can present
 * itself as a Bluetooth mouse to a host PC/console. Kept in its own class so
 * it is only ever class-loaded on phones new enough to support it — callers
 * must check `Build.VERSION.SDK_INT >= Build.VERSION_CODES.P` before
 * constructing one; this class is never referenced from code paths that run
 * on older devices.
 */
@RequiresApi(Build.VERSION_CODES.P)
class HidMouseController(private val context: Context) {

    var state by mutableStateOf(MouseLinkState.IDLE)
        private set
    var connectedDevice by mutableStateOf<BluetoothDevice?>(null)
        private set
    var lastError by mutableStateOf<String?>(null)
        private set

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter
    private var hidDevice: BluetoothHidDevice? = null
    private val mainExecutor: Executor = context.mainExecutor

    private val serviceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            hidDevice = proxy as BluetoothHidDevice
            registerApp()
        }

        override fun onServiceDisconnected(profile: Int) {
            hidDevice = null
            connectedDevice = null
            state = MouseLinkState.IDLE
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            state = if (registered) MouseLinkState.REGISTERED else MouseLinkState.IDLE
            if (!registered) connectedDevice = null
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedDevice = device
                    state = MouseLinkState.CONNECTED
                }
                BluetoothProfile.STATE_CONNECTING -> state = MouseLinkState.CONNECTING
                BluetoothProfile.STATE_DISCONNECTED, BluetoothProfile.STATE_DISCONNECTING -> {
                    if (connectedDevice?.address == device?.address) connectedDevice = null
                    if (state != MouseLinkState.IDLE) state = MouseLinkState.REGISTERED
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            // Only one input report exists; reply with an all-zero (no movement/no buttons) report.
            hidDevice?.replyReport(device, type, id, byteArrayOf(0, 0, 0, 0))
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            // A plain relative mouse has nothing for the host to set; ignore.
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {}

        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {}

        override fun onVirtualCableUnplug(device: BluetoothDevice?) {
            if (connectedDevice?.address == device?.address) connectedDevice = null
            state = MouseLinkState.REGISTERED
        }
    }

    /** Begins registering this phone as a HID mouse app. Call once BLUETOOTH_CONNECT is granted. */
    @SuppressLint("MissingPermission")
    fun start() {
        val a = adapter
        if (a == null) {
            state = MouseLinkState.UNSUPPORTED
            lastError = "No Bluetooth adapter on this device."
            return
        }
        if (!a.isEnabled) {
            state = MouseLinkState.ERROR
            lastError = "Turn on Bluetooth and try again."
            return
        }
        if (hidDevice != null) {
            registerApp()
            return
        }
        state = MouseLinkState.REGISTERING
        val ok = a.getProfileProxy(context, serviceListener, BluetoothProfile.HID_DEVICE)
        if (!ok) {
            state = MouseLinkState.UNSUPPORTED
            lastError = "The Bluetooth HID Device profile isn't available on this phone."
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerApp() {
        val hid = hidDevice ?: return
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "PhonePad Mouse",
            "Bluetooth mouse from PhonePad",
            "PhonePad",
            BluetoothHidDevice.SUBCLASS1_MOUSE,
            REPORT_DESCRIPTOR,
        )
        val qos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
            800, 9, 0, 11250, 11250,
        )
        try {
            hid.registerApp(sdp, null, qos, mainExecutor, hidCallback)
        } catch (e: Exception) {
            state = MouseLinkState.ERROR
            lastError = e.message
        }
    }

    /** Bonded (paired) devices — the HID profile can only reconnect to hosts already paired in Android's Bluetooth settings. */
    @SuppressLint("MissingPermission")
    fun bondedHosts(): List<BluetoothDevice> = adapter?.bondedDevices?.toList() ?: emptyList()

    @SuppressLint("MissingPermission")
    fun connectTo(device: BluetoothDevice) {
        try {
            state = MouseLinkState.CONNECTING
            hidDevice?.connect(device)
        } catch (e: Exception) {
            state = MouseLinkState.ERROR
            lastError = e.message
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnectFrom(device: BluetoothDevice) {
        try {
            hidDevice?.disconnect(device)
        } catch (_: Exception) {
        }
    }

    /** Sends one relative-mouse HID report. dx/dy/wheel are clamped to the descriptor's signed-8-bit range. */
    @SuppressLint("MissingPermission")
    fun move(dx: Int, dy: Int, buttons: Int, wheel: Int = 0) {
        val hid = hidDevice ?: return
        val device = connectedDevice ?: return
        val report = byteArrayOf(
            buttons.toByte(),
            dx.coerceIn(-127, 127).toByte(),
            dy.coerceIn(-127, 127).toByte(),
            wheel.coerceIn(-127, 127).toByte(),
        )
        try {
            hid.sendReport(device, REPORT_ID, report)
        } catch (_: Exception) {
            // Host may have gone out of range; swallow — state callback will reflect disconnects.
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        try {
            connectedDevice?.let { hidDevice?.disconnect(it) }
            hidDevice?.unregisterApp()
        } catch (_: Exception) {
        }
        try {
            hidDevice?.let { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) }
        } catch (_: Exception) {
        }
        hidDevice = null
        connectedDevice = null
        state = MouseLinkState.IDLE
    }

    companion object {
        const val REPORT_ID = 1

        /**
         * Mouse report descriptor: 3 buttons (left/right/middle) + 5 padding bits,
         * then relative X, Y, wheel — each a signed 8-bit value. 4-byte report body
         * (buttons, x, y, wheel), report ID 1.
         */
        val REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
            0x05, 0x01, // Usage Page (Generic Desktop)
            0x09, 0x02, // Usage (Mouse)
            0xA1.toByte(), 0x01, // Collection (Application)
            0x85.toByte(), REPORT_ID.toByte(), //   Report Id (1)
            0x09, 0x01, //   Usage (Pointer)
            0xA1.toByte(), 0x00, //   Collection (Physical)
            0x05, 0x09, //     Usage Page (Buttons)
            0x19, 0x01, //     Usage Minimum (1)
            0x29, 0x03, //     Usage Maximum (3)
            0x15, 0x00, //     Logical Minimum (0)
            0x25, 0x01, //     Logical Maximum (1)
            0x95.toByte(), 0x03, //     Report Count (3)
            0x75, 0x01, //     Report Size (1)
            0x81.toByte(), 0x02, //     Input (Data, Var, Abs) — button states
            0x95.toByte(), 0x01, //     Report Count (1)
            0x75, 0x05, //     Report Size (5)
            0x81.toByte(), 0x01, //     Input (Const) — padding
            0x05, 0x01, //     Usage Page (Generic Desktop)
            0x09, 0x30, //     Usage (X)
            0x09, 0x31, //     Usage (Y)
            0x09, 0x38, //     Usage (Wheel)
            0x15, 0x81.toByte(), //     Logical Minimum (-127)
            0x25, 0x7F, //     Logical Maximum (127)
            0x75, 0x08, //     Report Size (8)
            0x95.toByte(), 0x03, //     Report Count (3)
            0x81.toByte(), 0x06, //     Input (Data, Var, Rel) — X, Y, wheel
            0xC0.toByte(), //   End Collection
            0xC0.toByte(), // End Collection
        )
    }
}

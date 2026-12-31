package com.phonepad.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Wire protocol v1 (shared with receiver/phonepad_receiver.py):
 *   offset 0: magic "PP" (2 bytes)
 *   offset 2: version u8 (=1)
 *   offset 3: reserved u8 (=0)
 *   offset 4: sequence u16 LE (wraps)
 *   offset 6: left X  i16 LE (-1000..1000, -1000 = full left)
 *   offset 8: left Y  i16 LE (-1000 = full up, +1000 = full down; screen coords)
 *   offset 10: right X i16 LE
 *   offset 12: right Y i16 LE
 *   offset 14: LT u8 (0..255)
 *   offset 15: RT u8 (0..255)
 *   offset 16: buttons u16 LE bitmask (see [Btn])
 * Total: 18 bytes.
 */
object Btn {
    const val A = 1 shl 0
    const val B = 1 shl 1
    const val X = 1 shl 2
    const val Y = 1 shl 3
    const val LB = 1 shl 4
    const val RB = 1 shl 5
    const val LT_DIGITAL = 1 shl 6
    const val RT_DIGITAL = 1 shl 7
    const val BACK = 1 shl 8
    const val START = 1 shl 9
    const val L3 = 1 shl 10
    const val R3 = 1 shl 11
    const val DPAD_UP = 1 shl 12
    const val DPAD_DOWN = 1 shl 13
    const val DPAD_LEFT = 1 shl 14
    const val DPAD_RIGHT = 1 shl 15
    const val DPAD_MASK = DPAD_UP or DPAD_DOWN or DPAD_LEFT or DPAD_RIGHT
}

data class PadPacket(
    val lx: Float = 0f,
    val ly: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f,
    val lt: Int = 0,
    val rt: Int = 0,
    val buttons: Int = 0,
)

/** Compose-backed live pad state, mutated by touch handlers, read by the sender loop. */
class PadStateHolder {
    var lx by mutableStateOf(0f)
    var ly by mutableStateOf(0f)
    var rx by mutableStateOf(0f)
    var ry by mutableStateOf(0f)
    var lt by mutableIntStateOf(0)
    var rt by mutableIntStateOf(0)
    var buttons by mutableIntStateOf(0)

    fun setButton(bit: Int, down: Boolean) {
        buttons = if (down) buttons or bit else buttons and bit.inv()
    }

    fun setDpad(bit: Int?) {
        buttons = (buttons and Btn.DPAD_MASK.inv()) or (bit ?: 0)
    }

    fun setTrigger(isLeft: Boolean, value: Int) {
        if (isLeft) {
            lt = value.coerceIn(0, 255)
            setButton(Btn.LT_DIGITAL, value > 0)
        } else {
            rt = value.coerceIn(0, 255)
            setButton(Btn.RT_DIGITAL, value > 0)
        }
    }

    fun resetAll() {
        lx = 0f; ly = 0f; rx = 0f; ry = 0f
        lt = 0; rt = 0; buttons = 0
    }

    fun snapshot() = PadPacket(lx, ly, rx, ry, lt, rt, buttons)
}

/**
 * Sends [PadPacket]s over UDP to the receiver.
 *
 * Resilient against transient `sendto failed: EPERM` errors, which on Android are usually
 * caused by the socket having been created on (or implicitly bound to) a network that has
 * since gone away — e.g. a WiFi roam/AP switch, the OS tearing down the previous WiFi network
 * once VPN/another network becomes "active", or a firewall/VPN app installing routing rules
 * that reject traffic from sockets bound to the old interface. The fix is to never let a single
 * dead socket wedge the whole session: failures are caught, the socket is recreated and
 * re-bound to the currently active WiFi network (falling back to default routing if that isn't
 * available), and retries happen on an exponential-ish backoff instead of busy-looping or
 * crashing the sender coroutine. [status] exposes human-readable state for the UI readout.
 */
class UdpPadSender(context: Context, host: String, private val port: Int) {
    private val appContext = context.applicationContext
    private val address: InetAddress = InetAddress.getByName(host)
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var seq = 0

    private var socket: DatagramSocket? = null
    @Volatile private var activeWifiNetwork: Network? = null
    @Volatile private var forceRebind = true
    private var nextAttemptAtMs = 0L
    private var backoffMs = INITIAL_BACKOFF_MS
    private var consecutiveFailures = 0

    /** Human-readable connection state for the UI; updated from the send loop's thread. */
    var status by mutableStateOf("Connecting to ${host}:$port…")
        private set

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            activeWifiNetwork = network
            forceRebind = true // bind the next socket to the (new) WiFi network
        }

        override fun onLost(network: Network) {
            if (activeWifiNetwork == network) {
                activeWifiNetwork = null
                forceRebind = true // current socket may now be bound to a dead interface
            }
        }
    }

    init {
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager?.requestNetwork(request, networkCallback)
        } catch (e: Exception) {
            // No ACCESS_WIFI_STATE / old platform / no WiFi hardware: fall back to default routing.
            Log.w(TAG, "Could not request WiFi network updates, using default route: ${e.message}")
        }
    }

    fun send(pad: PadPacket) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextAttemptAtMs) return // backing off after a recent failure; skip this tick

        val activeSocket = ensureSocket()
        if (activeSocket == null) {
            scheduleRetry()
            return
        }

        val bytes = encode(pad)
        try {
            activeSocket.send(DatagramPacket(bytes, bytes.size, address, port))
            onSendSuccess()
        } catch (e: SocketException) {
            onSendFailure(e)
        } catch (e: IOException) {
            onSendFailure(e)
        }
    }

    fun close() {
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) { }
        try { socket?.close() } catch (_: Exception) { }
        socket = null
    }

    private fun encode(pad: PadPacket): ByteArray {
        val buf = ByteBuffer.allocate(PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('P'.code.toByte())
        buf.put('P'.code.toByte())
        buf.put(1) // version
        buf.put(0) // reserved
        buf.putShort((seq++ and 0xFFFF).toShort())
        buf.putShort(axis(pad.lx))
        buf.putShort(axis(pad.ly))
        buf.putShort(axis(pad.rx))
        buf.putShort(axis(pad.ry))
        buf.put(pad.lt.coerceIn(0, 255).toByte())
        buf.put(pad.rt.coerceIn(0, 255).toByte())
        buf.putShort(pad.buttons.toShort())
        return buf.array()
    }

    /** Returns the current socket, (re)creating and (re)binding it to WiFi if needed. */
    private fun ensureSocket(): DatagramSocket? {
        val existing = socket
        if (existing != null && !forceRebind) return existing
        return recreateSocket()
    }

    private fun recreateSocket(): DatagramSocket? {
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        return try {
            val newSocket = DatagramSocket()
            bindToActiveNetwork(newSocket)
            socket = newSocket
            forceRebind = false
            newSocket
        } catch (e: IOException) {
            Log.e(TAG, "Failed to create DatagramSocket: ${e.message}", e)
            null
        }
    }

    /** Binds to the active WiFi network via ConnectivityManager when possible, else leaves the
     *  socket on the OS default route (still correct, just not protected against roam races). */
    private fun bindToActiveNetwork(s: DatagramSocket) {
        val cm = connectivityManager ?: return
        val net = activeWifiNetwork ?: cm.activeNetwork ?: return
        try {
            net.bindSocket(s)
        } catch (e: IOException) {
            Log.w(TAG, "bindSocket to active network failed, using default route: ${e.message}")
        }
    }

    private fun onSendSuccess() {
        consecutiveFailures = 0
        backoffMs = INITIAL_BACKOFF_MS
        nextAttemptAtMs = 0L
        val connected = "Connected → ${address.hostAddress}:$port"
        if (status != connected) status = connected
    }

    private fun onSendFailure(e: Exception) {
        consecutiveFailures++
        forceRebind = true // socket may be bound to a now-dead network; recreate next attempt
        val reason = e.message ?: e.javaClass.simpleName
        Log.w(TAG, "UDP send failed (attempt #$consecutiveFailures): $reason", e)
        status = if (consecutiveFailures == 1) {
            "Reconnecting… ($reason)"
        } else {
            "Reconnecting… ($reason, retry #$consecutiveFailures)"
        }
        scheduleRetry()
    }

    private fun scheduleRetry() {
        nextAttemptAtMs = SystemClock.elapsedRealtime() + backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
    }

    private fun axis(v: Float): Short =
        (v.coerceIn(-1f, 1f) * 1000f).roundToInt().coerceIn(-1000, 1000).toShort()

    companion object {
        const val PACKET_SIZE = 18
        const val DEFAULT_PORT = 48900
        private const val TAG = "UdpPadSender"
        private const val INITIAL_BACKOFF_MS = 100L
        private const val MAX_BACKOFF_MS = 3000L
    }
}

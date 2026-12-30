package com.phonepad.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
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

class UdpPadSender(host: String, private val port: Int) {
    private val socket = DatagramSocket()
    private val address: InetAddress = InetAddress.getByName(host)
    private var seq = 0

    fun send(pad: PadPacket) {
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
        val bytes = buf.array()
        socket.send(DatagramPacket(bytes, bytes.size, address, port))
    }

    fun close() {
        try { socket.close() } catch (_: Exception) { }
    }

    private fun axis(v: Float): Short =
        (v.coerceIn(-1f, 1f) * 1000f).roundToInt().coerceIn(-1000, 1000).toShort()

    companion object {
        const val PACKET_SIZE = 18
        const val DEFAULT_PORT = 48900
    }
}

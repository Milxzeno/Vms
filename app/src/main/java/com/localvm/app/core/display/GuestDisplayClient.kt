package com.localvm.app.core.display

import android.graphics.Bitmap
import android.view.KeyEvent as AndroidKeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

enum class DisplayConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    UNAVAILABLE
}

data class GuestDisplayState(
    val vmId: String? = null,
    val connectionState: DisplayConnectionState = DisplayConnectionState.DISCONNECTED,
    val framebuffer: Bitmap? = null,
    val frameSequence: Long = 0L,
    val guestWidth: Int = 720,
    val guestHeight: Int = 1280,
    val rendererLabel: String = "virtio-gpu (software/RFB)",
    val statusDetail: String = "Not connected"
)

/**
 * Real RFB 3.8 (VNC) client connecting strictly over 127.0.0.1 loopback to the VMM framebuffer.
 * Decodes live guest framebuffers into ARGB_8888 Bitmaps and forwards pointer + key events.
 * Never displays fabricated screenshots.
 */
class GuestDisplayClient {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sessionJob: Job? = null
    private var socket: Socket? = null
    private var outStream: DataOutputStream? = null

    private val _state = MutableStateFlow(GuestDisplayState())
    val state: StateFlow<GuestDisplayState> = _state.asStateFlow()

    fun connect(vmId: String, loopbackPort: Int, rendererLabel: String) {
        disconnect()
        _state.value = GuestDisplayState(
            vmId = vmId,
            connectionState = DisplayConnectionState.CONNECTING,
            rendererLabel = rendererLabel,
            statusDetail = "Connecting to loopback framebuffer 127.0.0.1:$loopbackPort..."
        )

        sessionJob = scope.launch {
            var activeBitmap: Bitmap? = null
            var pixels = IntArray(0)

            try {
                // Retry briefly while VMM opens its loopback RFB port after boot
                var connectedSock: Socket? = null
                repeat(10) {
                    if (!isActive) return@launch
                    val attempt = Socket()
                    val ok = runCatching {
                        attempt.connect(InetSocketAddress("127.0.0.1", loopbackPort), 600)
                    }.isSuccess
                    if (ok) {
                        connectedSock = attempt
                        return@repeat
                    } else {
                        runCatching { attempt.close() }
                        delay(400)
                    }
                }

                val sock = connectedSock ?: throw IllegalStateException(
                    "DISPLAY_UNAVAILABLE: Guest RFB server did not open on 127.0.0.1:$loopbackPort."
                )
                sock.soTimeout = 10_000
                socket = sock

                val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
                outStream = output

                // 1. RFB ProtocolVersion handshake (12 bytes)
                val serverVer = ByteArray(12)
                input.readFully(serverVer)
                output.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
                output.flush()

                // 2. Security negotiation (expect None = 1)
                val numSec = input.readUnsignedByte()
                if (numSec == 0) {
                    val reasonLen = input.readInt()
                    val reason = ByteArray(reasonLen.coerceIn(0, 512))
                    input.readFully(reason)
                    throw IllegalStateException("RFB security rejected: ${String(reason)}")
                }
                val secTypes = ByteArray(numSec)
                input.readFully(secTypes)
                if (!secTypes.contains(1.toByte())) {
                    throw IllegalStateException("RFB server requires unsupported auth type")
                }
                output.writeByte(1) // SecurityType None
                output.flush()

                val secResult = input.readInt()
                if (secResult != 0) {
                    throw IllegalStateException("RFB SecurityResult failed ($secResult)")
                }

                // 3. ClientInit (shared = 1) -> ServerInit
                output.writeByte(1)
                output.flush()

                var fbWidth = input.readUnsignedShort().coerceIn(128, 2560)
                var fbHeight = input.readUnsignedShort().coerceIn(128, 3200)
                val serverPixelFormat = ByteArray(16)
                input.readFully(serverPixelFormat)
                val nameLen = input.readInt().coerceIn(0, 256)
                val nameBytes = ByteArray(nameLen)
                input.readFully(nameBytes)

                // 4. Request 32-bpp little-endian RGBX pixel format
                output.writeByte(0) // SetPixelFormat
                output.write(byteArrayOf(0, 0, 0))
                output.writeByte(32) // bpp
                output.writeByte(24) // depth
                output.writeByte(0)  // big-endian = false
                output.writeByte(1)  // true-color = true
                output.writeShort(255) // red max
                output.writeShort(255) // green max
                output.writeShort(255) // blue max
                output.writeByte(16) // red shift
                output.writeByte(8)  // green shift
                output.writeByte(0)  // blue shift
                output.write(byteArrayOf(0, 0, 0))
                output.flush()

                // 5. SetEncodings: Raw (0) + DesktopSize (-223 / 0xFFFFFF21)
                output.writeByte(2)
                output.writeByte(0)
                output.writeShort(2)
                output.writeInt(0)
                output.writeInt(-223)
                output.flush()

                activeBitmap = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
                pixels = IntArray(fbWidth * fbHeight)

                _state.value = _state.value.copy(
                    connectionState = DisplayConnectionState.CONNECTED,
                    guestWidth = fbWidth,
                    guestHeight = fbHeight,
                    framebuffer = activeBitmap,
                    statusDetail = "Connected to ${String(nameBytes)} (${fbWidth}x${fbHeight})"
                )

                var incremental = 0
                while (isActive) {
                    // FramebufferUpdateRequest
                    output.writeByte(3)
                    output.writeByte(incremental)
                    output.writeShort(0)
                    output.writeShort(0)
                    output.writeShort(fbWidth)
                    output.writeShort(fbHeight)
                    output.flush()
                    incremental = 1

                    val msgType = input.readUnsignedByte()
                    when (msgType) {
                        0 -> { // FramebufferUpdate
                            input.readUnsignedByte() // padding
                            val numRects = input.readUnsignedShort()
                            for (r in 0 until numRects) {
                                val rx = input.readUnsignedShort()
                                val ry = input.readUnsignedShort()
                                val rw = input.readUnsignedShort()
                                val rh = input.readUnsignedShort()
                                val encoding = input.readInt()

                                if (encoding == -223) { // DesktopSize pseudo-encoding
                                    fbWidth = rw.coerceIn(128, 2560)
                                    fbHeight = rh.coerceIn(128, 3200)
                                    activeBitmap = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
                                    pixels = IntArray(fbWidth * fbHeight)
                                    incremental = 0
                                } else if (encoding == 0) { // Raw
                                    val rowBytes = ByteArray(rw * 4)
                                    for (row in 0 until rh) {
                                        input.readFully(rowBytes)
                                        val dstY = ry + row
                                        if (dstY < fbHeight) {
                                            for (col in 0 until rw) {
                                                val dstX = rx + col
                                                if (dstX < fbWidth) {
                                                    val off = col * 4
                                                    val b = rowBytes[off].toInt() and 0xFF
                                                    val g = rowBytes[off + 1].toInt() and 0xFF
                                                    val red = rowBytes[off + 2].toInt() and 0xFF
                                                    pixels[dstY * fbWidth + dstX] =
                                                        (0xFF shl 24) or (red shl 16) or (g shl 8) or b
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            activeBitmap?.setPixels(pixels, 0, fbWidth, 0, 0, fbWidth, fbHeight)
                            _state.value = _state.value.copy(
                                framebuffer = activeBitmap,
                                guestWidth = fbWidth,
                                guestHeight = fbHeight,
                                frameSequence = _state.value.frameSequence + 1L
                            )
                        }
                        2 -> Unit // Bell
                        3 -> { // ServerCutText
                            input.skipBytes(3)
                            val len = input.readInt().coerceIn(0, 65536)
                            input.skipBytes(len)
                        }
                        else -> Unit
                    }
                    delay(33L)
                }
            } catch (e: Exception) {
                if (isActive) {
                    _state.value = _state.value.copy(
                        connectionState = DisplayConnectionState.UNAVAILABLE,
                        statusDetail = e.message ?: "Guest display disconnected"
                    )
                }
            }
        }
    }

    fun sendPointerEvent(x: Int, y: Int, pressed: Boolean) {
        val out = outStream ?: return
        val gw = _state.value.guestWidth
        val gh = _state.value.guestHeight
        val clampedX = x.coerceIn(0, (gw - 1).coerceAtLeast(0))
        val clampedY = y.coerceIn(0, (gh - 1).coerceAtLeast(0))

        scope.launch {
            runCatching {
                synchronized(out) {
                    out.writeByte(5) // PointerEvent
                    out.writeByte(if (pressed) 1 else 0)
                    out.writeShort(clampedX)
                    out.writeShort(clampedY)
                    out.flush()
                }
            }
        }
    }

    fun sendAndroidKey(keyCode: Int, pressed: Boolean) {
        val keysym = mapAndroidKeyToX11Keysym(keyCode) ?: return
        val out = outStream ?: return
        scope.launch {
            runCatching {
                synchronized(out) {
                    out.writeByte(4) // KeyEvent
                    out.writeByte(if (pressed) 1 else 0)
                    out.writeShort(0)
                    out.writeInt(keysym)
                    out.flush()
                }
            }
        }
    }

    fun disconnect() {
        sessionJob?.cancel()
        sessionJob = null
        runCatching { socket?.close() }
        socket = null
        outStream = null
        _state.value = GuestDisplayState(
            connectionState = DisplayConnectionState.DISCONNECTED,
            statusDetail = "Disconnected"
        )
    }

    private fun mapAndroidKeyToX11Keysym(keyCode: Int): Int? = when (keyCode) {
        AndroidKeyEvent.KEYCODE_BACK -> 0xFF1B // Escape
        AndroidKeyEvent.KEYCODE_HOME -> 0xFF50 // Home
        AndroidKeyEvent.KEYCODE_ENTER -> 0xFF0D
        AndroidKeyEvent.KEYCODE_DEL -> 0xFF08
        AndroidKeyEvent.KEYCODE_SPACE -> 0x0020
        AndroidKeyEvent.KEYCODE_VOLUME_UP -> 0x1008FF13
        AndroidKeyEvent.KEYCODE_VOLUME_DOWN -> 0x1008FF11
        AndroidKeyEvent.KEYCODE_POWER -> 0x1008FF2A
        in AndroidKeyEvent.KEYCODE_A..AndroidKeyEvent.KEYCODE_Z ->
            'a'.code + (keyCode - AndroidKeyEvent.KEYCODE_A)
        in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 ->
            '0'.code + (keyCode - AndroidKeyEvent.KEYCODE_0)
        else -> null
    }
}

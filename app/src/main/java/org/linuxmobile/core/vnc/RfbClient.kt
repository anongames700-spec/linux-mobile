package org.linuxmobile.core.vnc

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.Inflater

/**
 * Pure embedded RFB 3.8 (VNC) client connecting directly to QEMU's internal
 * VNC server (127.0.0.1:<port>) without any external VNC application.
 *
 * Supported encodings: Raw (0), CopyRect (1), Zlib (6), DesktopSize (-223).
 * Supported features: KeyEvent, PointerEvent, ClientCutText, ServerCutText.
 */
class RfbClient(
    private val host: String = "127.0.0.1",
    private val port: Int = 5901,
    private val listener: Listener
) {
    interface Listener {
        fun onConnected(width: Int, height: Int, desktopName: String)
        fun onDesktopResized(width: Int, height: Int)
        fun onFramebufferUpdated(pixels: IntArray, width: Int, height: Int)
        fun onServerCutText(text: String)
        fun onDisconnected(reason: String)
    }

    private val running = AtomicBoolean(false)
    private var socket: Socket? = null
    private var output: DataOutputStream? = null
    private val writeLock = Any()
    private val writeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "RfbWriter-$port").apply { isDaemon = true }
    }

    @Volatile
    var framebufferWidth: Int = 0
        private set

    @Volatile
    var framebufferHeight: Int = 0
        private set

    private var framebuffer: IntArray = IntArray(0)
    private var rawScratch: ByteArray = ByteArray(0)
    private var zlibBuf: ByteArray = ByteArray(0)
    private val inflater = Inflater()
    private var readerThread: Thread? = null

    fun connect() {
        if (!running.compareAndSet(false, true)) return

        readerThread = Thread({
            try {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(host, port), 5000)
                sock.soTimeout = 0
                socket = sock

                val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 65536))
                val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 8192))
                output = out

                performHandshake(input, out)
                readLoop(input)
            } catch (e: Exception) {
                if (running.get()) {
                    listener.onDisconnected(e.message ?: e.javaClass.simpleName)
                }
            } finally {
                disconnectInternal()
            }
        }, "RfbClient-$port").also { it.start() }
    }

    fun disconnect() {
        running.set(false)
        disconnectInternal()
    }

    private fun disconnectInternal() {
        running.set(false)
        try {
            socket?.close()
        } catch (_: IOException) {
        }
        socket = null
        output = null
        writeExecutor.shutdownNow()
        inflater.end()
    }

    @Throws(IOException::class)
    private fun performHandshake(input: DataInputStream, out: DataOutputStream) {
        // 1. ProtocolVersion
        val versionBytes = ByteArray(12)
        input.readFully(versionBytes)
        val serverVersion = String(versionBytes, StandardCharsets.US_ASCII)
        if (!serverVersion.startsWith("RFB ")) {
            throw IOException("Invalid RFB greeting: $serverVersion")
        }
        // Negotiate RFB 003.008 (fallback 003.003 for older servers)
        val clientVer = if (serverVersion >= "RFB 003.008") "RFB 003.008\n" else "RFB 003.003\n"
        out.write(clientVer.toByteArray(StandardCharsets.US_ASCII))
        out.flush()

        // 2. Security handshake
        if (clientVer.startsWith("RFB 003.008")) {
            val numTypes = input.readUnsignedByte()
            if (numTypes == 0) {
                val reasonLen = input.readInt()
                val reasonBytes = ByteArray(reasonLen.coerceIn(0, 4096))
                input.readFully(reasonBytes)
                throw IOException("Server rejected connection: ${String(reasonBytes)}")
            }
            val types = ByteArray(numTypes)
            input.readFully(types)
            if (!types.contains(SECURITY_NONE.toByte())) {
                throw IOException("Server does not offer unauthenticated local VNC (SecurityType None)")
            }
            out.writeByte(SECURITY_NONE)
            out.flush()

            val secResult = input.readInt()
            if (secResult != 0) {
                val reasonLen = input.readInt()
                val reasonBytes = ByteArray(reasonLen.coerceIn(0, 4096))
                input.readFully(reasonBytes)
                throw IOException("Security handshake failed: ${String(reasonBytes)}")
            }
        } else {
            val secType = input.readInt()
            if (secType != SECURITY_NONE) {
                throw IOException("Unsupported legacy security type: $secType")
            }
        }

        // 3. ClientInit (shared = 1)
        out.writeByte(1)
        out.flush()

        // 4. ServerInit
        val width = input.readUnsignedShort()
        val height = input.readUnsignedShort()
        val pixelFormat = ByteArray(16)
        input.readFully(pixelFormat)
        val nameLen = input.readInt()
        val nameBytes = ByteArray(nameLen.coerceIn(0, 1024))
        input.readFully(nameBytes)
        val desktopName = String(nameBytes, StandardCharsets.UTF_8)

        allocateFramebuffer(width, height)

        // 5. SetPixelFormat: 32bpp, depth 24, little-endian, true-color, R=16, G=8, B=0 (Android ARGB_8888)
        out.writeByte(MSG_SET_PIXEL_FORMAT)
        out.writeByte(0); out.writeByte(0); out.writeByte(0) // padding
        out.writeByte(32) // bits-per-pixel
        out.writeByte(24) // depth
        out.writeByte(0)  // big-endian = false
        out.writeByte(1)  // true-color = true
        out.writeShort(255); out.writeShort(255); out.writeShort(255) // max R, G, B
        out.writeByte(16) // red-shift
        out.writeByte(8)  // green-shift
        out.writeByte(0)  // blue-shift
        out.writeByte(0); out.writeByte(0); out.writeByte(0) // padding

        // 6. SetEncodings
        val encodings = intArrayOf(
            ENCODING_ZLIB,
            ENCODING_COPY_RECT,
            ENCODING_RAW,
            ENCODING_DESKTOP_SIZE
        )
        out.writeByte(MSG_SET_ENCODINGS)
        out.writeByte(0) // padding
        out.writeShort(encodings.size)
        for (enc in encodings) {
            out.writeInt(enc)
        }
        out.flush()

        listener.onConnected(width, height, desktopName)

        // Request initial full framebuffer update
        requestFramebufferUpdate(incremental = false)
    }

    private fun allocateFramebuffer(width: Int, height: Int) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        framebufferWidth = safeW
        framebufferHeight = safeH
        framebuffer = IntArray(safeW * safeH) { 0xFF000000.toInt() }
    }

    @Throws(IOException::class)
    private fun readLoop(input: DataInputStream) {
        while (running.get()) {
            val messageType = input.readUnsignedByte()
            when (messageType) {
                SERVER_FRAMEBUFFER_UPDATE -> {
                    input.readUnsignedByte() // padding
                    val numRects = input.readUnsignedShort()
                    var dirty = false
                    for (i in 0 until numRects) {
                        val x = input.readUnsignedShort()
                        val y = input.readUnsignedShort()
                        val w = input.readUnsignedShort()
                        val h = input.readUnsignedShort()
                        val enc = input.readInt()
                        when (enc) {
                            ENCODING_RAW -> {
                                readRawRect(input, x, y, w, h)
                                dirty = true
                            }
                            ENCODING_COPY_RECT -> {
                                val srcX = input.readUnsignedShort()
                                val srcY = input.readUnsignedShort()
                                applyCopyRect(srcX, srcY, x, y, w, h)
                                dirty = true
                            }
                            ENCODING_ZLIB -> {
                                readZlibRect(input, x, y, w, h)
                                dirty = true
                            }
                            ENCODING_DESKTOP_SIZE -> {
                                allocateFramebuffer(w, h)
                                listener.onDesktopResized(w, h)
                                requestFramebufferUpdate(incremental = false)
                            }
                            else -> throw IOException("Unsupported VNC encoding: $enc")
                        }
                    }
                    if (dirty) {
                        listener.onFramebufferUpdated(framebuffer, framebufferWidth, framebufferHeight)
                    }
                    requestFramebufferUpdate(incremental = true)
                }
                SERVER_SET_COLOUR_MAP_ENTRIES -> {
                    input.readUnsignedByte() // padding
                    input.readUnsignedShort() // first-colour
                    val count = input.readUnsignedShort()
                    input.skipBytes(count * 6)
                }
                SERVER_BELL -> {
                    // Ignored
                }
                SERVER_CUT_TEXT -> {
                    input.skipBytes(3)
                    val len = input.readInt().coerceIn(0, 1024 * 1024)
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    listener.onServerCutText(String(bytes, StandardCharsets.ISO_8859_1))
                }
                else -> throw IOException("Unknown RFB server message type: $messageType")
            }
        }
    }

    @Throws(IOException::class)
    private fun readRawRect(input: DataInputStream, x: Int, y: Int, w: Int, h: Int) {
        val byteLen = w * h * 4
        if (rawScratch.size < byteLen) {
            rawScratch = ByteArray(byteLen)
        }
        input.readFully(rawScratch, 0, byteLen)
        blitPixels(rawScratch, x, y, w, h)
    }

    @Throws(IOException::class)
    private fun readZlibRect(input: DataInputStream, x: Int, y: Int, w: Int, h: Int) {
        val compressedLen = input.readInt()
        if (compressedLen < 0 || compressedLen > 64 * 1024 * 1024) {
            throw IOException("Invalid zlib rect length: $compressedLen")
        }
        if (zlibBuf.size < compressedLen) {
            zlibBuf = ByteArray(compressedLen)
        }
        input.readFully(zlibBuf, 0, compressedLen)

        val expectedBytes = w * h * 4
        if (rawScratch.size < expectedBytes) {
            rawScratch = ByteArray(expectedBytes)
        }
        inflater.setInput(zlibBuf, 0, compressedLen)
        var total = 0
        while (total < expectedBytes) {
            val inflated = inflater.inflate(rawScratch, total, expectedBytes - total)
            if (inflated == 0) {
                if (inflater.needsInput() || inflater.finished()) break
            }
            total += inflated
        }
        blitPixels(rawScratch, x, y, w, h)
    }

    private fun blitPixels(src: ByteArray, x: Int, y: Int, w: Int, h: Int) {
        val fbW = framebufferWidth
        val fbH = framebufferHeight
        val fb = framebuffer
        var si = 0
        for (row in 0 until h) {
            val dstY = y + row
            if (dstY !in 0 until fbH) {
                si += w * 4
                continue
            }
            val rowOffset = dstY * fbW
            for (col in 0 until w) {
                val dstX = x + col
                val b = src[si].toInt() and 0xFF
                val g = src[si + 1].toInt() and 0xFF
                val r = src[si + 2].toInt() and 0xFF
                si += 4
                if (dstX in 0 until fbW) {
                    fb[rowOffset + dstX] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
    }

    private fun applyCopyRect(srcX: Int, srcY: Int, dstX: Int, dstY: Int, w: Int, h: Int) {
        val fbW = framebufferWidth
        val fbH = framebufferHeight
        val fb = framebuffer
        val yRange = if (dstY > srcY) (h - 1 downTo 0) else (0 until h)
        for (row in yRange) {
            val sy = srcY + row
            val dy = dstY + row
            if (sy !in 0 until fbH || dy !in 0 until fbH) continue
            val copyW = minOf(w, fbW - srcX, fbW - dstX)
            if (copyW <= 0) continue
            System.arraycopy(fb, sy * fbW + srcX, fb, dy * fbW + dstX, copyW)
        }
    }

    fun requestFramebufferUpdate(incremental: Boolean) {
        val out = output ?: return
        val w = framebufferWidth
        val h = framebufferHeight
        if (w <= 0 || h <= 0 || writeExecutor.isShutdown) return
        writeExecutor.execute {
            synchronized(writeLock) {
                try {
                    out.writeByte(MSG_FRAMEBUFFER_UPDATE_REQUEST)
                    out.writeByte(if (incremental) 1 else 0)
                    out.writeShort(0)
                    out.writeShort(0)
                    out.writeShort(w)
                    out.writeShort(h)
                    out.flush()
                } catch (_: IOException) {
                }
            }
        }
    }

    fun sendPointerEvent(buttonMask: Int, x: Int, y: Int) {
        val out = output ?: return
        if (writeExecutor.isShutdown) return
        val clampedX = x.coerceIn(0, (framebufferWidth - 1).coerceAtLeast(0))
        val clampedY = y.coerceIn(0, (framebufferHeight - 1).coerceAtLeast(0))
        writeExecutor.execute {
            synchronized(writeLock) {
                try {
                    out.writeByte(MSG_POINTER_EVENT)
                    out.writeByte(buttonMask)
                    out.writeShort(clampedX)
                    out.writeShort(clampedY)
                    out.flush()
                } catch (_: IOException) {
                }
            }
        }
    }

    fun sendKeyEvent(keysym: Int, down: Boolean) {
        if (keysym == 0 || writeExecutor.isShutdown) return
        val out = output ?: return
        writeExecutor.execute {
            synchronized(writeLock) {
                try {
                    out.writeByte(MSG_KEY_EVENT)
                    out.writeByte(if (down) 1 else 0)
                    out.writeShort(0) // padding
                    out.writeInt(keysym)
                    out.flush()
                } catch (_: IOException) {
                }
            }
        }
    }

    fun sendKeyPress(keysym: Int) {
        sendKeyEvent(keysym, true)
        sendKeyEvent(keysym, false)
    }

    fun sendClientCutText(text: String) {
        val out = output ?: return
        if (writeExecutor.isShutdown) return
        val bytes = text.toByteArray(StandardCharsets.ISO_8859_1)
        writeExecutor.execute {
            synchronized(writeLock) {
                try {
                    out.writeByte(MSG_CLIENT_CUT_TEXT)
                    out.writeByte(0); out.writeByte(0); out.writeByte(0)
                    out.writeInt(bytes.size)
                    out.write(bytes)
                    out.flush()
                } catch (_: IOException) {
                }
            }
        }
    }

    companion object {
        private const val SECURITY_NONE = 1

        private const val MSG_SET_PIXEL_FORMAT = 0
        private const val MSG_SET_ENCODINGS = 2
        private const val MSG_FRAMEBUFFER_UPDATE_REQUEST = 3
        private const val MSG_KEY_EVENT = 4
        private const val MSG_POINTER_EVENT = 5
        private const val MSG_CLIENT_CUT_TEXT = 6

        private const val SERVER_FRAMEBUFFER_UPDATE = 0
        private const val SERVER_SET_COLOUR_MAP_ENTRIES = 1
        private const val SERVER_BELL = 2
        private const val SERVER_CUT_TEXT = 3

        const val ENCODING_RAW = 0
        const val ENCODING_COPY_RECT = 1
        const val ENCODING_ZLIB = 6
        const val ENCODING_DESKTOP_SIZE = -223

        const val BUTTON_LEFT = 1
        const val BUTTON_MIDDLE = 2
        const val BUTTON_RIGHT = 4
        const val BUTTON_WHEEL_UP = 8
        const val BUTTON_WHEEL_DOWN = 16
    }
}

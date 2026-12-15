package ai.openclaw.companion.server

import android.os.Process
import ai.openclaw.companion.ClawApp
import ai.openclaw.companion.access.AccessGate
import ai.openclaw.companion.service.ClawAccessibilityService
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated low-latency binary TCP server for touch/key input commands (127.0.0.1:18792).
 *
 * Runs with `TCP_NODELAY` in parallel with [FrameStreamServer] (:18791) so small 8-12 byte
 * gesture packets never wait behind multi-megabyte frame transfers.
 *
 * Wire format: big-endian (Python struct `!`).
 * Every command except PING includes a `flags: u8` byte:
 *   bit 0 (0x01) = FLAG_ASYNC   -> fire-and-forget dispatchGesture (no wait for completion)
 *   bit 1 (0x02) = FLAG_NO_ACK  -> suppress 2-byte [opcode, status] response
 */
class InputControlServer(private val port: Int) {

    companion object {
        // Request opcodes
        const val OP_TAP = 0x01
        const val OP_SWIPE = 0x02
        const val OP_LONG_PRESS = 0x03
        const val OP_MULTI_TAP = 0x04
        const val OP_TOUCH_DOWN = 0x05
        const val OP_TOUCH_MOVE = 0x06
        const val OP_TOUCH_UP = 0x07
        const val OP_KEY = 0x08
        const val OP_PING = 0x09

        // Flags
        const val FLAG_ASYNC = 0x01
        const val FLAG_NO_ACK = 0x02

        // Global keys
        const val KEY_BACK = 1
        const val KEY_HOME = 2
        const val KEY_RECENTS = 3
        const val KEY_NOTIFICATIONS = 4
        const val KEY_QUICK_SETTINGS = 5
        const val KEY_POWER = 6

        // Status codes
        const val STATUS_OK = 0
        const val STATUS_FAILED = 1
        const val STATUS_NO_ACCESSIBILITY = 2
        const val STATUS_BAD_CMD = 3
        /** The app on screen is off limits in Claw Companion's App access settings. */
        const val STATUS_BLOCKED = 4

        /** How long a look at the active app is reused, so game loops don't pay for it on every touch. */
        private const val ACCESS_CHECK_MAX_AGE_MS = 250L
    }

    private val running = AtomicBoolean(false)
    private val clientIdCounter = AtomicInteger(0)
    private val activeClients = CopyOnWriteArraySet<Socket>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    val listeningPort: Int
        get() = serverSocket?.localPort ?: port

    fun isRunning(): Boolean = running.get()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8)
        serverSocket = ss

        val t = Thread({
            while (running.get()) {
                val client = try {
                    ss.accept()
                } catch (_: IOException) {
                    if (!running.get()) break
                    continue
                }
                handleClientAsync(client)
            }
        }, "ClawInputAccept-$port").apply {
            isDaemon = true
            start()
        }
        acceptThread = t
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        for (sock in activeClients) {
            try { sock.close() } catch (_: Exception) {}
        }
        activeClients.clear()
        acceptThread = null
    }

    private fun isBlocked(): Boolean {
        val ctx = ClawApp.instance ?: return false
        return AccessGate.appBlocked(ctx, ACCESS_CHECK_MAX_AGE_MS) != null
    }

    private fun handleClientAsync(socket: Socket) {
        val id = clientIdCounter.incrementAndGet()
        activeClients.add(socket)
        Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            } catch (_: Exception) {}

            try {
                socket.tcpNoDelay = true
                val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 4096))
                val out = socket.getOutputStream()
                val ack = ByteArray(2)

                while (running.get() && !socket.isClosed) {
                    val op = input.read()
                    if (op == -1) break

                    if (op == OP_PING) {
                        ack[0] = OP_PING.toByte()
                        ack[1] = STATUS_OK.toByte()
                        out.write(ack, 0, 2)
                        out.flush()
                        continue
                    }

                    val service = ClawAccessibilityService.instance
                    // App access limits; keys are checked in OP_KEY, where back/home/recents always work.
                    val blocked = op != OP_KEY && isBlocked()
                    var noAck = false
                    val status: Int = when (op) {
                        OP_TAP -> {
                            val flags = input.readUnsignedByte()
                            val x = input.readUnsignedShort()
                            val y = input.readUnsignedShort()
                            val dur = input.readUnsignedShort().toLong().coerceAtLeast(1L)
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val async = (flags and FLAG_ASYNC) != 0
                            if (service == null) STATUS_NO_ACCESSIBILITY
                            else if (blocked) STATUS_BLOCKED
                            else if (service.tap(x, y, dur, async)) STATUS_OK else STATUS_FAILED
                        }

                        OP_SWIPE -> {
                            val flags = input.readUnsignedByte()
                            val x1 = input.readUnsignedShort()
                            val y1 = input.readUnsignedShort()
                            val x2 = input.readUnsignedShort()
                            val y2 = input.readUnsignedShort()
                            val dur = input.readUnsignedShort().toLong().coerceAtLeast(1L)
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val async = (flags and FLAG_ASYNC) != 0
                            if (service == null) STATUS_NO_ACCESSIBILITY
                            else if (blocked) STATUS_BLOCKED
                            else if (service.swipe(x1, y1, x2, y2, dur, async)) STATUS_OK else STATUS_FAILED
                        }

                        OP_LONG_PRESS -> {
                            val flags = input.readUnsignedByte()
                            val x = input.readUnsignedShort()
                            val y = input.readUnsignedShort()
                            val dur = input.readUnsignedShort().toLong().coerceAtLeast(1L)
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val async = (flags and FLAG_ASYNC) != 0
                            if (service == null) STATUS_NO_ACCESSIBILITY
                            else if (blocked) STATUS_BLOCKED
                            else if (service.longPress(x, y, dur, async)) STATUS_OK else STATUS_FAILED
                        }

                        OP_MULTI_TAP -> {
                            val flags = input.readUnsignedByte()
                            val dur = input.readUnsignedShort().toLong().coerceAtLeast(1L)
                            val count = input.readUnsignedByte()
                            val points = ArrayList<Pair<Int, Int>>(count)
                            for (i in 0 until count) {
                                val px = input.readUnsignedShort()
                                val py = input.readUnsignedShort()
                                points.add(Pair(px, py))
                            }
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val async = (flags and FLAG_ASYNC) != 0
                            if (service == null) STATUS_NO_ACCESSIBILITY
                            else if (blocked) STATUS_BLOCKED
                            else if (service.multiTap(points, dur, async)) STATUS_OK else STATUS_FAILED
                        }

                        OP_TOUCH_DOWN -> {
                            val flags = input.readUnsignedByte()
                            val x = input.readUnsignedShort()
                            val y = input.readUnsignedShort()
                            val dur = input.readUnsignedShort().toLong().coerceAtLeast(1L)
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val async = (flags and FLAG_ASYNC) != 0
                            if (service == null) STATUS_NO_ACCESSIBILITY
                            else if (blocked) STATUS_BLOCKED
                            else if (service.touchDown(x, y, dur, async)) STATUS_OK else STATUS_FAILED
                        }

                        OP_TOUCH_MOVE -> {
                            val flags = input.readUnsignedByte()
                            val x = input.readUnsignedShort()
                            val y = input.readUnsignedShort()
                            val dur = input.readUnsignedShort().toLong().coerceAtLeast(1L)
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val async = (flags and FLAG_ASYNC) != 0
                            if (service == null) STATUS_NO_ACCESSIBILITY
                            else if (blocked) STATUS_BLOCKED
                            else if (service.touchMove(x, y, dur, async)) STATUS_OK else STATUS_FAILED
                        }

                        OP_TOUCH_UP -> {
                            val flags = input.readUnsignedByte()
                            val x = input.readUnsignedShort()
                            val y = input.readUnsignedShort()
                            val dur = input.readUnsignedShort().toLong().coerceAtLeast(1L)
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val async = (flags and FLAG_ASYNC) != 0
                            if (service == null) STATUS_NO_ACCESSIBILITY
                            else if (blocked) STATUS_BLOCKED
                            else if (service.touchUp(x, y, dur, async)) STATUS_OK else STATUS_FAILED
                        }

                        OP_KEY -> {
                            val flags = input.readUnsignedByte()
                            val keyCode = input.readUnsignedByte()
                            noAck = (flags and FLAG_NO_ACK) != 0
                            val escape = keyCode == KEY_BACK || keyCode == KEY_HOME || keyCode == KEY_RECENTS
                            if (service == null) {
                                STATUS_NO_ACCESSIBILITY
                            } else if (!escape && isBlocked()) {
                                STATUS_BLOCKED
                            } else {
                                val ok = when (keyCode) {
                                    KEY_BACK -> service.pressBack()
                                    KEY_HOME -> service.pressHome()
                                    KEY_RECENTS -> service.pressRecents()
                                    KEY_NOTIFICATIONS -> service.pressNotifications()
                                    KEY_QUICK_SETTINGS -> service.pressQuickSettings()
                                    KEY_POWER -> service.pressPowerDialog()
                                    else -> false
                                }
                                if (ok) STATUS_OK else STATUS_FAILED
                            }
                        }

                        else -> {
                            ack[0] = op.toByte()
                            ack[1] = STATUS_BAD_CMD.toByte()
                            out.write(ack, 0, 2)
                            out.flush()
                            break
                        }
                    }

                    if (!noAck) {
                        ack[0] = op.toByte()
                        ack[1] = status.toByte()
                        out.write(ack, 0, 2)
                        out.flush()
                    }
                }
            } catch (_: EOFException) {
                // Clean disconnect
            } catch (_: IOException) {
                // Socket closed
            } finally {
                activeClients.remove(socket)
                try { socket.close() } catch (_: Exception) {}
            }
        }, "ClawInputClient-$id").apply {
            isDaemon = true
            start()
        }
    }
}

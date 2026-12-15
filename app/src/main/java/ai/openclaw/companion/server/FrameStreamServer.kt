package ai.openclaw.companion.server

import android.content.Context
import android.os.Process
import ai.openclaw.companion.access.AccessGate
import ai.openclaw.companion.service.ScreenCaptureManager
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated low-latency binary TCP server for raw RGBA_8888 frames (127.0.0.1:18791).
 *
 * Separate from [InputControlServer] (127.0.0.1:18792) so multi-megabyte screen transfers
 * never head-of-line block tiny tap/swipe commands.
 *
 * Wire format: big-endian (network byte order, Python struct `!`).
 * Every response begins with a fixed 36-byte header (`!BBHHHHHIIQQ`):
 *   status:u8, format:u8, width:u16, height:u16, nativeWidth:u16, nativeHeight:u16,
 *   flags:u16, rowStride:u32, payloadLen:u32, seq:u64, timestampNs:u64
 * followed immediately by `payloadLen` raw bytes (0 bytes when status != OK).
 */
class FrameStreamServer(
    private val port: Int,
    private val context: Context
) {
    companion object {
        const val HEADER_SIZE = 36

        // Request opcodes
        const val OP_GET_FRAME = 0x01
        const val OP_GET_ROI = 0x02
        const val OP_CONFIGURE = 0x03
        const val OP_START_PUSH = 0x04
        const val OP_RELEASE = 0x05
        const val OP_INFO = 0x06
        const val OP_STOP_PUSH = 0x07

        // Response status codes
        const val STATUS_OK = 0
        const val STATUS_UNCHANGED = 1
        const val STATUS_NOT_GRANTED = 2
        const val STATUS_ERROR = 3
        /** The app on screen is off limits in Claw Companion's App access settings; no pixels sent. */
        const val STATUS_BLOCKED = 4
        private const val ACCESS_CHECK_MAX_AGE_MS = 250L

        // Pixel format
        const val FORMAT_RGBA_8888 = 0

        // Info flags
        const val FLAG_GRANTED = 0x01
        const val FLAG_WARM = 0x02

        private const val SEND_BUFFER_BYTES = 4 * 1024 * 1024
        private const val IDLE_TIMEOUT_UNCHANGED = 0xFFFF_FFFFL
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
        ss.bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8)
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
        }, "ClawFrameAccept-$port").apply {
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

    private fun isBlocked(): Boolean = AccessGate.appBlocked(context, ACCESS_CHECK_MAX_AGE_MS) != null

    private fun handleClientAsync(socket: Socket) {
        val id = clientIdCounter.incrementAndGet()
        activeClients.add(socket)
        Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            } catch (_: Exception) {}

            try {
                socket.tcpNoDelay = true
                socket.sendBufferSize = SEND_BUFFER_BYTES
                val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 4096))
                val out = BufferedOutputStream(socket.getOutputStream(), 65536)
                val hdrBytes = ByteArray(HEADER_SIZE)
                val hdrBuf = ByteBuffer.wrap(hdrBytes).order(ByteOrder.BIG_ENDIAN)
                var roiScratch = ByteArray(0)

                while (running.get() && !socket.isClosed) {
                    val op = input.read()
                    if (op == -1) break

                    when (op) {
                        OP_GET_FRAME -> {
                            val afterSeq = input.readLong()
                            val waitMs = input.readUnsignedShort().toLong()
                            if (isBlocked()) {
                                writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_BLOCKED)
                                out.flush()
                                continue
                            }
                            val res = ScreenCaptureManager.acquireFrame(
                                context = context,
                                afterSeq = afterSeq,
                                waitTimeoutMs = waitMs
                            )
                            writeAcquireResult(out, hdrBytes, hdrBuf, res)
                        }

                        OP_GET_ROI -> {
                            val afterSeq = input.readLong()
                            val waitMs = input.readUnsignedShort().toLong()
                            val rx = input.readUnsignedShort()
                            val ry = input.readUnsignedShort()
                            val rw = input.readUnsignedShort()
                            val rh = input.readUnsignedShort()
                            if (isBlocked()) {
                                writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_BLOCKED)
                                out.flush()
                                continue
                            }

                            val res = ScreenCaptureManager.acquireFrame(
                                context = context,
                                afterSeq = afterSeq,
                                waitTimeoutMs = waitMs
                            )
                            when (res) {
                                is ScreenCaptureManager.AcquireResult.Frame -> {
                                    res.lease.use { lease ->
                                        val s = lease.slot
                                        val x0 = rx.coerceIn(0, s.width)
                                        val y0 = ry.coerceIn(0, s.height)
                                        val x1 = (rx + rw).coerceIn(x0, s.width)
                                        val y1 = (ry + rh).coerceIn(y0, s.height)
                                        val cw = x1 - x0
                                        val ch = y1 - y0
                                        if (cw <= 0 || ch <= 0) {
                                            writeHeader(
                                                out, hdrBytes, hdrBuf,
                                                status = STATUS_ERROR,
                                                width = s.width, height = s.height,
                                                nativeWidth = s.nativeWidth, nativeHeight = s.nativeHeight,
                                                rowStride = 0, payloadLen = 0,
                                                seq = s.seq, timestampNs = s.timestampNs
                                            )
                                            out.flush()
                                        } else {
                                            val rowBytes = cw * s.pixelStride
                                            val payloadLen = rowBytes * ch
                                            if (roiScratch.size < payloadLen) {
                                                roiScratch = ByteArray(payloadLen)
                                            }
                                            var dstOff = 0
                                            val colOff = x0 * s.pixelStride
                                            for (row in 0 until ch) {
                                                val srcOff = (y0 + row) * s.rowStride + colOff
                                                System.arraycopy(s.data, srcOff, roiScratch, dstOff, rowBytes)
                                                dstOff += rowBytes
                                            }
                                            writeHeader(
                                                out, hdrBytes, hdrBuf,
                                                status = STATUS_OK,
                                                width = cw, height = ch,
                                                nativeWidth = s.nativeWidth, nativeHeight = s.nativeHeight,
                                                rowStride = rowBytes, payloadLen = payloadLen,
                                                seq = s.seq, timestampNs = s.timestampNs
                                            )
                                            out.write(roiScratch, 0, payloadLen)
                                            out.flush()
                                        }
                                    }
                                }
                                else -> writeAcquireResult(out, hdrBytes, hdrBuf, res)
                            }
                        }

                        OP_CONFIGURE -> {
                            val w = input.readUnsignedShort()
                            val h = input.readUnsignedShort()
                            val timeoutRaw = input.readInt().toLong() and 0xFFFF_FFFFL
                            val timeoutArg = if (timeoutRaw == IDLE_TIMEOUT_UNCHANGED) null else timeoutRaw
                            ScreenCaptureManager.configure(w, h, timeoutArg)
                            writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_OK)
                            out.flush()
                        }

                        OP_START_PUSH -> {
                            val maxFps = input.readUnsignedShort()
                            val minIntervalNs = if (maxFps > 0) 1_000_000_000L / maxFps else 0L
                            var lastSeq = 0L
                            var lastSendNs = 0L

                            ScreenCaptureManager.beginPushSession()
                            try {
                                while (running.get() && !socket.isClosed) {
                                    if (input.available() > 0) {
                                        // Allow client to send OP_STOP_PUSH / OP_RELEASE / OP_CONFIGURE
                                        break
                                    }
                                    if (minIntervalNs > 0L && lastSendNs > 0L) {
                                        val elapsed = System.nanoTime() - lastSendNs
                                        val sleepNs = minIntervalNs - elapsed
                                        if (sleepNs > 500_000L) {
                                            try {
                                                Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                                            } catch (_: InterruptedException) {
                                                break
                                            }
                                        }
                                    }

                                    if (isBlocked()) {
                                        // Tell the client once per frame interval and keep waiting for an allowed app.
                                        writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_BLOCKED)
                                        out.flush()
                                        lastSendNs = System.nanoTime()
                                        try { Thread.sleep(500L) } catch (_: InterruptedException) { break }
                                        continue
                                    }
                                    val res = ScreenCaptureManager.acquireFrame(
                                        context = context,
                                        afterSeq = lastSeq,
                                        waitTimeoutMs = 500L
                                    )
                                    when (res) {
                                        is ScreenCaptureManager.AcquireResult.Frame -> {
                                            res.lease.use { lease ->
                                                val s = lease.slot
                                                lastSeq = s.seq
                                                lastSendNs = System.nanoTime()
                                                writeHeader(
                                                    out, hdrBytes, hdrBuf,
                                                    status = STATUS_OK,
                                                    width = s.width, height = s.height,
                                                    nativeWidth = s.nativeWidth, nativeHeight = s.nativeHeight,
                                                    rowStride = s.rowStride, payloadLen = s.byteLength,
                                                    seq = s.seq, timestampNs = s.timestampNs
                                                )
                                                out.write(s.data, 0, s.byteLength)
                                                out.flush()
                                            }
                                        }
                                        is ScreenCaptureManager.AcquireResult.Unchanged -> {
                                            // Keep looping quietly on static screen; push session suppresses idle pause
                                        }
                                        is ScreenCaptureManager.AcquireResult.NotGranted -> {
                                            writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_NOT_GRANTED)
                                            out.flush()
                                            break
                                        }
                                        is ScreenCaptureManager.AcquireResult.Error -> {
                                            writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_ERROR)
                                            out.flush()
                                            break
                                        }
                                    }
                                }
                            } finally {
                                ScreenCaptureManager.endPushSession()
                            }
                        }

                        OP_RELEASE -> {
                            ScreenCaptureManager.releaseVirtualDisplay()
                            writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_OK)
                            out.flush()
                        }

                        OP_INFO, OP_STOP_PUSH -> {
                            writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_OK)
                            out.flush()
                        }

                        else -> {
                            writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_ERROR)
                            out.flush()
                            break
                        }
                    }
                }
            } catch (_: EOFException) {
                // Clean disconnect
            } catch (_: IOException) {
                // Socket closed
            } finally {
                activeClients.remove(socket)
                try { socket.close() } catch (_: Exception) {}
                if (activeClients.isEmpty()) {
                    ScreenCaptureManager.touchIdleTimer()
                }
            }
        }, "ClawFrameClient-$id").apply {
            isDaemon = true
            start()
        }
    }

    private fun writeAcquireResult(
        out: BufferedOutputStream,
        hdrBytes: ByteArray,
        hdrBuf: ByteBuffer,
        res: ScreenCaptureManager.AcquireResult
    ) {
        when (res) {
            is ScreenCaptureManager.AcquireResult.Frame -> {
                res.lease.use { lease ->
                    val s = lease.slot
                    writeHeader(
                        out, hdrBytes, hdrBuf,
                        status = STATUS_OK,
                        width = s.width, height = s.height,
                        nativeWidth = s.nativeWidth, nativeHeight = s.nativeHeight,
                        rowStride = s.rowStride, payloadLen = s.byteLength,
                        seq = s.seq, timestampNs = s.timestampNs
                    )
                    out.write(s.data, 0, s.byteLength)
                    out.flush()
                }
            }
            is ScreenCaptureManager.AcquireResult.Unchanged -> {
                writeHeader(
                    out, hdrBytes, hdrBuf,
                    status = STATUS_UNCHANGED,
                    width = res.width, height = res.height,
                    nativeWidth = res.nativeWidth, nativeHeight = res.nativeHeight,
                    rowStride = 0, payloadLen = 0,
                    seq = res.seq, timestampNs = 0L
                )
                out.flush()
            }
            is ScreenCaptureManager.AcquireResult.NotGranted -> {
                writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_NOT_GRANTED)
                out.flush()
            }
            is ScreenCaptureManager.AcquireResult.Error -> {
                writeInfoHeader(out, hdrBytes, hdrBuf, STATUS_ERROR)
                out.flush()
            }
        }
    }

    private fun writeInfoHeader(
        out: BufferedOutputStream,
        hdrBytes: ByteArray,
        hdrBuf: ByteBuffer,
        status: Int
    ) {
        val dims = ScreenCaptureManager.getScreenMetrics(context)
        val (tw, th) = ScreenCaptureManager.resolveTargetSize(dims, null, null)
        writeHeader(
            out, hdrBytes, hdrBuf,
            status = status,
            width = tw, height = th,
            nativeWidth = dims.width, nativeHeight = dims.height,
            rowStride = 0, payloadLen = 0,
            seq = ScreenCaptureManager.latestSeq(),
            timestampNs = 0L
        )
    }

    private fun writeHeader(
        out: BufferedOutputStream,
        hdrBytes: ByteArray,
        hdrBuf: ByteBuffer,
        status: Int,
        width: Int,
        height: Int,
        nativeWidth: Int,
        nativeHeight: Int,
        rowStride: Int,
        payloadLen: Int,
        seq: Long,
        timestampNs: Long
    ) {
        var flags = 0
        if (ScreenCaptureManager.isGranted) flags = flags or FLAG_GRANTED
        if (ScreenCaptureManager.isWarm()) flags = flags or FLAG_WARM

        hdrBuf.clear()
        hdrBuf.put(status.toByte())
        hdrBuf.put(FORMAT_RGBA_8888.toByte())
        hdrBuf.putShort(width.toShort())
        hdrBuf.putShort(height.toShort())
        hdrBuf.putShort(nativeWidth.toShort())
        hdrBuf.putShort(nativeHeight.toShort())
        hdrBuf.putShort(flags.toShort())
        hdrBuf.putInt(rowStride)
        hdrBuf.putInt(payloadLen)
        hdrBuf.putLong(seq)
        hdrBuf.putLong(timestampNs)
        out.write(hdrBytes, 0, HEADER_SIZE)
    }
}

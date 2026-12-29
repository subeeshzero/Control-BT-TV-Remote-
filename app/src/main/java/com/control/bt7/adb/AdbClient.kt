package com.control.bt7.adb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AdbClient(private val crypto: AdbCrypto) {

    companion object {
        const val ADB_PORT = 5555

        private const val A_CNXN = 0x4e584e43
        private const val A_AUTH = 0x48545541
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_CLSE = 0x45534c43
        private const val A_WRTE = 0x45545257

        private const val A_VERSION = 0x01000000
        private const val MAX_DATA = 65536

        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
    }

    private data class AdbMessage(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray
    )

    private class AdbStream(val localId: Int) {
        @Volatile
        var remoteId: Int = 0
        val openLatch = CountDownLatch(1)
        val closeLatch = CountDownLatch(1)
        @Volatile
        var writeOkayLatch: CountDownLatch? = null
        @Volatile
        var closed: Boolean = false
        val incoming = LinkedBlockingQueue<ByteArray>()
    }

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private val writeLock = Any()
    private val execLock = Any()
    private val markerLock = Any()

    private val connected = AtomicBoolean(false)
    private val localIdCounter = AtomicInteger(1)
    private val cmdSeq = AtomicInteger(1)
    private val activeStreams = ConcurrentHashMap<Int, AdbStream>()

    @Volatile
    private var remoteMaxData: Int = 4096

    @Volatile
    private var shellLocalId: Int = 0

    @Volatile
    private var shellRemoteId: Int = 0

    @Volatile
    private var pendingOkayLatch: CountDownLatch? = null

    @Volatile
    private var shellOpenLatch: CountDownLatch? = null

    private var expectedMarker: String? = null
    private var markerLatch: CountDownLatch? = null
    private val outputTail = StringBuilder()

    private var readerThread: Thread? = null

    var deviceName: String = "Android TV"
        private set

    fun isConnected(): Boolean = connected.get() && socket?.isClosed == false

    fun connect(
        host: String,
        port: Int = ADB_PORT,
        onWaitingApproval: () -> Unit,
        onDisconnected: (String) -> Unit
    ) {
        close()
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 4500)
        s.tcpNoDelay = true
        s.soTimeout = 45_000

        socket = s
        val dis = DataInputStream(s.getInputStream())
        val os = s.getOutputStream()
        input = dis
        output = os

        sendPacket(A_CNXN, A_VERSION, MAX_DATA, "host::\u0000".toByteArray(Charsets.US_ASCII))

        var sentSignature = false
        var cnxnPayload: String? = null

        while (true) {
            val msg = readPacket(dis)
            when (msg.command) {
                A_AUTH -> {
                    if (msg.arg0 == AUTH_TOKEN) {
                        if (!sentSignature) {
                            sentSignature = true
                            val sig = crypto.signAdbToken(msg.payload)
                            sendPacket(A_AUTH, AUTH_SIGNATURE, 0, sig)
                        } else {
                            onWaitingApproval()
                            val pubPayload = crypto.getAdbPublicKeyPayload()
                            sendPacket(A_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload)
                        }
                    }
                }

                A_CNXN -> {
                    remoteMaxData = msg.arg1.coerceIn(4096, MAX_DATA)
                    cnxnPayload = String(msg.payload, Charsets.UTF_8).trimEnd('\u0000')
                    break
                }

                else -> {
                    throw IOException("Unexpected ADB handshake response: 0x${msg.command.toString(16)}")
                }
            }
        }

        deviceName = parseModelName(cnxnPayload) ?: host
        s.soTimeout = 0
        connected.set(true)

        readerThread = Thread {
            try {
                while (connected.get() && !s.isClosed) {
                    val msg = readPacket(dis)
                    when (msg.command) {
                        A_OKAY -> {
                            if (msg.arg1 == shellLocalId) {
                                if (shellRemoteId == 0) {
                                    shellRemoteId = msg.arg0
                                    shellOpenLatch?.countDown()
                                } else {
                                    pendingOkayLatch?.countDown()
                                }
                            } else {
                                val stream = activeStreams[msg.arg1]
                                if (stream != null) {
                                    if (stream.remoteId == 0) {
                                        stream.remoteId = msg.arg0
                                        stream.openLatch.countDown()
                                    } else {
                                        stream.writeOkayLatch?.countDown()
                                    }
                                }
                            }
                        }

                        A_WRTE -> {
                            if (msg.arg1 == shellLocalId && msg.arg0 != 0) {
                                try {
                                    sendPacket(A_OKAY, shellLocalId, msg.arg0, ByteArray(0))
                                } catch (_: Exception) {
                                }
                                if (msg.payload.isNotEmpty()) {
                                    val chunk = String(msg.payload, Charsets.UTF_8)
                                    synchronized(markerLock) {
                                        val target = expectedMarker
                                        if (target != null) {
                                            outputTail.append(chunk)
                                            if (outputTail.length > 1024) {
                                                outputTail.delete(0, outputTail.length - 512)
                                            }
                                            if (outputTail.contains(target)) {
                                                expectedMarker = null
                                                outputTail.setLength(0)
                                                markerLatch?.countDown()
                                            }
                                        }
                                    }
                                }
                            } else {
                                val stream = activeStreams[msg.arg1]
                                if (stream != null && msg.arg0 != 0) {
                                    try {
                                        sendPacket(A_OKAY, stream.localId, msg.arg0, ByteArray(0))
                                    } catch (_: Exception) {
                                    }
                                    if (msg.payload.isNotEmpty()) {
                                        stream.incoming.offer(msg.payload)
                                    }
                                }
                            }
                        }

                        A_CLSE -> {
                            if (msg.arg1 == shellLocalId) {
                                shellRemoteId = 0
                                pendingOkayLatch?.countDown()
                                shellOpenLatch?.countDown()
                                synchronized(markerLock) {
                                    markerLatch?.countDown()
                                }
                            } else {
                                val stream = activeStreams[msg.arg1]
                                if (stream != null) {
                                    stream.closed = true
                                    stream.openLatch.countDown()
                                    stream.writeOkayLatch?.countDown()
                                    stream.closeLatch.countDown()
                                    stream.incoming.offer(ByteArray(0))
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                if (connected.getAndSet(false)) {
                    wakeAllStreams()
                    onDisconnected("Disconnected from TV")
                }
            }
        }.apply {
            name = "AdbReader"
            isDaemon = true
            start()
        }

        openPersistentShell()
    }

    private fun wakeAllStreams() {
        for ((_, stream) in activeStreams) {
            stream.closed = true
            stream.openLatch.countDown()
            stream.writeOkayLatch?.countDown()
            stream.closeLatch.countDown()
            stream.incoming.offer(ByteArray(0))
        }
        activeStreams.clear()
    }

    private fun openPersistentShell() {
        val localId = localIdCounter.getAndIncrement()
        shellLocalId = localId
        shellRemoteId = 0
        val latch = CountDownLatch(1)
        shellOpenLatch = latch

        sendPacket(A_OPEN, localId, 0, "shell:\u0000".toByteArray(Charsets.US_ASCII))
        if (!latch.await(5, TimeUnit.SECONDS) || shellRemoteId == 0) {
            throw IOException("Failed to open ADB shell on TV")
        }
    }

    private fun openStream(destination: String, timeoutMs: Long = 8000L): AdbStream {
        if (!isConnected()) throw IOException("Not connected to TV")
        val localId = localIdCounter.getAndIncrement()
        val stream = AdbStream(localId)
        activeStreams[localId] = stream
        try {
            sendPacket(A_OPEN, localId, 0, (destination + "\u0000").toByteArray(Charsets.UTF_8))
            if (!stream.openLatch.await(timeoutMs, TimeUnit.MILLISECONDS) || stream.remoteId == 0) {
                activeStreams.remove(localId)
                throw IOException("Failed to open ADB stream: $destination")
            }
            return stream
        } catch (e: Exception) {
            activeStreams.remove(localId)
            throw e
        }
    }

    private fun writeStreamBytes(stream: AdbStream, data: ByteArray, length: Int = data.size) {
        val maxPacket = remoteMaxData.coerceIn(4096, 32768)
        var offset = 0
        while (offset < length) {
            if (!isConnected() || stream.closed) {
                throw IOException("ADB stream closed during transfer")
            }
            val chunkLen = minOf(maxPacket, length - offset)
            val slice = if (offset == 0 && chunkLen == data.size) {
                data
            } else {
                data.copyOfRange(offset, offset + chunkLen)
            }
            val okLatch = CountDownLatch(1)
            stream.writeOkayLatch = okLatch
            sendPacket(A_WRTE, stream.localId, stream.remoteId, slice)
            if (!okLatch.await(25, TimeUnit.SECONDS)) {
                throw IOException("Timed out waiting for TV acknowledgement")
            }
            if (!isConnected() || stream.closed) {
                throw IOException("TV closed stream during transfer")
            }
            offset += chunkLen
        }
    }

    private fun closeStream(stream: AdbStream) {
        activeStreams.remove(stream.localId)
        val rid = stream.remoteId
        if (!stream.closed && rid != 0 && isConnected()) {
            try {
                sendPacket(A_CLSE, stream.localId, rid, ByteArray(0))
            } catch (_: Exception) {
            }
        }
        stream.closed = true
    }

    /**
     * Executes an isolated one-shot ADB shell command and returns its complete stdout/stderr output.
     * Does NOT interfere with the persistent remote-control shell stream!
     */
    fun execCommandOutput(command: String, timeoutMs: Long = 20_000L): String {
        val stream = openStream("shell:$command", timeoutMs = 8000L)
        val baos = ByteArrayOutputStream()
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) {
                    throw IOException("Command timed out on TV")
                }
                val chunk = stream.incoming.poll(minOf(remaining, 1000L), TimeUnit.MILLISECONDS)
                if (chunk != null) {
                    if (chunk.isEmpty() && stream.closed) {
                        break
                    }
                    if (chunk.isNotEmpty()) {
                        baos.write(chunk)
                    }
                } else if (stream.closed || !isConnected()) {
                    break
                }
            }
            return baos.toString("UTF-8").trim()
        } finally {
            closeStream(stream)
        }
    }

    /**
     * Pushes a file to the TV via standard ADB sync: protocol with real-time byte progress.
     */
    fun pushFile(
        inputStream: InputStream,
        totalBytes: Long,
        remotePath: String,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit
    ) {
        val stream = openStream("sync:", timeoutMs = 10_000L)
        try {
            // 1. SEND <len> "<remotePath>,33188" (0100644 regular file)
            val specBytes = "$remotePath,33188".toByteArray(Charsets.UTF_8)
            val sendFrame = ByteBuffer.allocate(8 + specBytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("SEND".toByteArray(Charsets.US_ASCII))
                putInt(specBytes.size)
                put(specBytes)
            }.array()
            writeStreamBytes(stream, sendFrame)

            // 2. DATA <len> <bytes> chunks (each fits cleanly in a single ADB WRTE packet!)
            val dataChunkMax = (remoteMaxData - 8).coerceIn(1024, 32760)
            val readBuf = ByteArray(dataChunkMax)
            val frameBuf = ByteArray(8 + dataChunkMax)
            frameBuf[0] = 'D'.code.toByte()
            frameBuf[1] = 'A'.code.toByte()
            frameBuf[2] = 'T'.code.toByte()
            frameBuf[3] = 'A'.code.toByte()

            var sentTotal = 0L
            var lastReportedBytes = -1L
            while (true) {
                val n = inputStream.read(readBuf, 0, dataChunkMax)
                if (n <= 0) break
                frameBuf[4] = (n and 0xFF).toByte()
                frameBuf[5] = ((n ushr 8) and 0xFF).toByte()
                frameBuf[6] = ((n ushr 16) and 0xFF).toByte()
                frameBuf[7] = ((n ushr 24) and 0xFF).toByte()
                System.arraycopy(readBuf, 0, frameBuf, 8, n)
                writeStreamBytes(stream, frameBuf, 8 + n)
                sentTotal += n
                if (sentTotal - lastReportedBytes >= 65536L || sentTotal >= totalBytes) {
                    lastReportedBytes = sentTotal
                    onProgress(sentTotal, totalBytes)
                }
            }
            onProgress(sentTotal, maxOf(totalBytes, sentTotal))

            // 3. DONE <mtime_seconds>
            val mtimeSec = (System.currentTimeMillis() / 1000L).toInt()
            val doneFrame = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("DONE".toByteArray(Charsets.US_ASCII))
                putInt(mtimeSec)
            }.array()
            writeStreamBytes(stream, doneFrame)

            // 4. Read 8-byte sync response (OKAY or FAIL + length)
            val respBuf = ByteArrayOutputStream()
            val deadline = System.currentTimeMillis() + 20_000L
            while (respBuf.size() < 8) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) throw IOException("Timed out waiting for TV sync confirmation")
                val chunk = stream.incoming.poll(minOf(rem, 500L), TimeUnit.MILLISECONDS)
                if (chunk != null) {
                    if (chunk.isEmpty() && stream.closed) break
                    if (chunk.isNotEmpty()) respBuf.write(chunk)
                } else if (stream.closed || !isConnected()) {
                    break
                }
            }
            val headerArr = respBuf.toByteArray()
            if (headerArr.size < 8) {
                throw IOException("Incomplete TV sync response")
            }
            val respId = String(headerArr, 0, 4, Charsets.US_ASCII)
            val respLen = ByteBuffer.wrap(headerArr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (respId == "FAIL") {
                val errOut = ByteArrayOutputStream()
                if (headerArr.size > 8) {
                    errOut.write(headerArr, 8, headerArr.size - 8)
                }
                while (errOut.size() < respLen) {
                    val chunk = stream.incoming.poll(1500L, TimeUnit.MILLISECONDS) ?: break
                    if (chunk.isEmpty() && stream.closed) break
                    errOut.write(chunk)
                }
                val errMsg = errOut.toString("UTF-8").trim().ifBlank { "Transfer rejected by TV" }
                throw IOException(errMsg)
            }
            if (respId != "OKAY") {
                throw IOException("Unexpected TV sync status: $respId")
            }

            // 5. QUIT cleanly
            val quitFrame = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("QUIT".toByteArray(Charsets.US_ASCII))
                putInt(0)
            }.array()
            try {
                writeStreamBytes(stream, quitFrame)
            } catch (_: Exception) {
            }
        } finally {
            closeStream(stream)
        }
    }

    /**
     * Runs a shell command on TV and waits until the TV actually finishes executing it!
     * Uses split-quote echo (__C""B_N__) so PTY input echo never triggers early completion.
     */
    fun runShellCommandSync(command: String, timeoutMs: Long = 1200L): Boolean {
        synchronized(execLock) {
            if (!isConnected()) throw IOException("Not connected to TV")
            if (shellRemoteId == 0) {
                openPersistentShell()
            }
            val seq = cmdSeq.getAndIncrement()
            val fullMarker = "__CB_${seq}__"
            val splitEcho = "__C\"\"B_${seq}__"

            val doneLatch = CountDownLatch(1)
            synchronized(markerLock) {
                outputTail.setLength(0)
                expectedMarker = fullMarker
                markerLatch = doneLatch
            }

            val payload = "$command; echo $splitEcho\n".toByteArray(Charsets.UTF_8)
            val okLatch = CountDownLatch(1)
            pendingOkayLatch = okLatch
            sendPacket(A_WRTE, shellLocalId, shellRemoteId, payload)
            okLatch.await(1500, TimeUnit.MILLISECONDS)

            val completed = doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
            synchronized(markerLock) {
                if (expectedMarker == fullMarker) {
                    expectedMarker = null
                    outputTail.setLength(0)
                }
            }
            return completed
        }
    }

    /**
     * Lightweight TV liveness check for Watchdog (detects main power switch OFF).
     */
    fun ping(timeoutMs: Long = 3500L): Boolean {
        return try {
            runShellCommandSync("true", timeoutMs)
        } catch (_: Exception) {
            false
        }
    }

    fun close() {
        connected.set(false)
        try {
            if (shellLocalId != 0 && shellRemoteId != 0) {
                sendPacket(A_CLSE, shellLocalId, shellRemoteId, ByteArray(0))
            }
        } catch (_: Exception) {
        }
        shellLocalId = 0
        shellRemoteId = 0
        pendingOkayLatch?.countDown()
        shellOpenLatch?.countDown()
        synchronized(markerLock) {
            expectedMarker = null
            markerLatch?.countDown()
        }
        wakeAllStreams()
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        input = null
        output = null
    }

    private fun sendPacket(command: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        val os = output ?: throw IOException("ADB stream closed")
        var checksum = 0
        for (b in payload) {
            checksum += (b.toInt() and 0xFF)
        }
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(command)
            putInt(arg0)
            putInt(arg1)
            putInt(payload.size)
            putInt(checksum)
            putInt(command xor -1)
        }.array()

        synchronized(writeLock) {
            os.write(header)
            if (payload.isNotEmpty()) {
                os.write(payload)
            }
            os.flush()
        }
    }

    private fun readPacket(dis: DataInputStream): AdbMessage {
        val headerBytes = ByteArray(24)
        dis.readFully(headerBytes)
        val bb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val command = bb.int
        val arg0 = bb.int
        val arg1 = bb.int
        val length = bb.int
        val _check = bb.int
        val _magic = bb.int

        if (length < 0 || length > 2 * 1024 * 1024) {
            throw IOException("Invalid ADB packet size: $length")
        }
        val payload = ByteArray(length)
        if (length > 0) {
            dis.readFully(payload)
        }
        return AdbMessage(command, arg0, arg1, payload)
    }

    private fun parseModelName(cnxn: String?): String? {
        if (cnxn.isNullOrBlank()) return null
        val match = Regex("ro\\.product\\.model=([^;]+)").find(cnxn)
        if (match != null) return match.groupValues[1].trim()
        val devMatch = Regex("ro\\.product\\.device=([^;]+)").find(cnxn)
        if (devMatch != null) return devMatch.groupValues[1].trim()
        return null
    }
}

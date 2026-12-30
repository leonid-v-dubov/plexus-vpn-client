package ing.plexus.vpn.api

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLException

/** SSLEngine-driven TLS channel over an already-connected socket that writes
 * the initial ClientHello flight as several small TCP writes instead of the
 * single write a library socket would emit. DPI systems that match the
 * ClientHello inside one TCP segment fail to reassemble fragmented flows;
 * the stream semantics of TCP make this invisible to any conformant server.
 *
 * The engine is driven manually because SSLSocket writes go kernel-direct
 * and cannot be intercepted. Fragmentation applies ONLY to the first flight
 * (the ClientHello); everything after is written verbatim per wrap output.
 * Certificate validation is untouched — the default strict trust manager of
 * the supplied [SSLContext] still verifies the chain and hostname. */
internal class FragmentingTlsChannel(
    private val socket: Socket,
    host: String,
    port: Int,
    sslContext: SSLContext = SSLContext.getDefault(),
    private val fragmentBytes: Int = DefaultFragmentBytes,
    private val fragmentDelayMs: Long = DefaultFragmentDelayMs,
) {
    private val engine: SSLEngine = sslContext.createSSLEngine(host, port).apply {
        useClientMode = true
    }
    private val input: InputStream = socket.getInputStream()
    private val output: OutputStream = socket.getOutputStream()

    /** Accumulates inbound encrypted bytes not yet consumed by the engine.
     * Invariant between calls: read-mode, position at the first unconsumed
     * byte, limit at the end of received data. */
    private var netIn: ByteBuffer = ByteBuffer.allocate(NetBufferInitial)
    private var firstFlight = true
    private var closed = false

    init {
        netIn.flip() // start empty in read-mode
    }

    @Throws(IOException::class)
    fun handshake(timeoutMs: Long = HandshakeTimeoutMs) {
        val deadline = System.currentTimeMillis() + timeoutMs
        engine.beginHandshake()
        var status = engine.handshakeStatus
        while (status != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING &&
            status != SSLEngineResult.HandshakeStatus.FINISHED
        ) {
            if (System.currentTimeMillis() > deadline) throw IOException("tls handshake deadline")
            when (status) {
                SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    val out = wrap(ByteBuffer.allocate(0))
                    writeNetwork(out, fragment = firstFlight)
                    firstFlight = false
                    status = engine.handshakeStatus
                }
                SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                    if (!netIn.hasRemaining()) refillNetIn()
                    val result = unwrapInto(ByteBuffer.allocate(engine.session.applicationBufferSize + 64))
                    if (result == -1) throw EOFException("tls closed during handshake")
                    status = engine.handshakeStatus
                }
                SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                    runTasks()
                    status = engine.handshakeStatus
                }
                else -> status = engine.handshakeStatus
            }
        }
    }

    /** Encrypts and writes [plain] application bytes. Writes after the first
     * flight are not fragmented: DPI-relevant bytes live in the ClientHello. */
    @Throws(IOException::class)
    fun write(plain: ByteArray) {
        val remaining = ByteBuffer.wrap(plain)
        while (remaining.hasRemaining()) {
            val out = wrap(remaining)
            writeNetwork(out, fragment = false)
        }
    }

    /** Decrypted plaintext waiting to be handed out by [read]. Kept in
     * read-mode between calls. */
    private var pending: ByteBuffer = ByteBuffer.allocate(0).apply { flip() }

    /** Reads decrypted application bytes into [target], returning the count or
     * -1 at end of stream. Post-handshake TLS control records (session tickets,
     * key updates) are consumed transparently. */
    @Throws(IOException::class)
    fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (pending.hasRemaining()) {
                val count = minOf(pending.remaining(), length)
                pending.get(target, offset, count)
                return count
            }
            val app = ByteBuffer.allocate(engine.session.applicationBufferSize + 64)
            val produced = unwrapInto(app)
            if (produced > 0) {
                app.flip()
                pending = app
                continue
            }
            if (produced == -1) return -1
            // zero production: handshake noise consumed or underflow refilled — loop
        }
    }

    @Throws(IOException::class)
    fun close() {
        if (closed) return
        closed = true
        try {
            engine.closeOutbound()
            val out = wrap(ByteBuffer.allocate(0))
            if (out.isNotEmpty()) writeNetwork(out, fragment = false)
        } catch (_: IOException) {
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    // --- internals ---

    private fun wrap(plain: ByteBuffer): ByteArray {
        val netOut = ByteBuffer.allocate(engine.session.packetBufferSize + 64)
        val result = engine.wrap(plain, netOut)
        if (result.status == SSLEngineResult.Status.BUFFER_OVERFLOW) throw SSLException("wrap overflow")
        netOut.flip()
        val bytes = ByteArray(netOut.remaining())
        netOut.get(bytes)
        return bytes
    }

    /** Consumes network bytes into [app]. Returns the number of plaintext
     * bytes produced, or -1 when the stream is closed. Refills the inbound
     * accumulation buffer from the socket on underflow. */
    private fun unwrapInto(app: ByteBuffer): Int {
        while (true) {
            val result = engine.unwrap(netIn, app)
            when (result.status) {
                SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                    refillNetIn()
                    // retry with more bytes
                }
                SSLEngineResult.Status.BUFFER_OVERFLOW -> throw SSLException("unwrap overflow")
                SSLEngineResult.Status.CLOSED -> {
                    if (engine.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runTasks()
                    return if (app.position() > 0) app.position() else -1
                }
                else -> {
                    if (engine.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runTasks()
                    return app.position()
                }
            }
        }
    }

    /** Moves netIn into write-mode preserving the unconsumed tail, reads more
     * bytes from the socket, flips back to read-mode. */
    private fun refillNetIn() {
        netIn.compact() // unconsumed tail moves to front, now write-mode
        if (netIn.remaining() == 0) {
            val bigger = ByteBuffer.allocate(netIn.capacity() * 2)
            netIn.flip()
            bigger.put(netIn)
            netIn = bigger
        }
        val chunk = ByteArray(minOf(8192, netIn.remaining().coerceAtLeast(1)))
        val read = input.read(chunk)
        if (read < 0) throw EOFException("tls stream closed by peer")
        netIn.put(chunk, 0, read)
        netIn.flip() // back to read-mode
    }

    private fun writeNetwork(bytes: ByteArray, fragment: Boolean) {
        if (bytes.isEmpty()) return
        if (!fragment || bytes.size <= fragmentBytes) {
            output.write(bytes)
            output.flush()
            return
        }
        var pos = 0
        while (pos < bytes.size) {
            val len = minOf(fragmentBytes, bytes.size - pos)
            output.write(bytes, pos, len)
            output.flush()
            if (fragmentDelayMs > 0) {
                try {
                    Thread.sleep(fragmentDelayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            pos += len
        }
    }

    private fun runTasks() {
        var task = engine.delegatedTask
        while (task != null) {
            task.run()
            task = engine.delegatedTask
        }
    }

    companion object {
        const val DefaultFragmentBytes = 40
        const val DefaultFragmentDelayMs = 10L
        const val HandshakeTimeoutMs = 12_000L
        private const val NetBufferInitial = 17 * 1024
    }
}

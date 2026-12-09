package io.github.mattburns.maglet.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The wire format: open a TCP connection, send one line of JSON, read one line
 * of JSON back, close. Plain java.net, so it runs the same on Android and in
 * unit tests.
 */
private const val MAX_LINE_BYTES = 8 * 1024 * 1024

private fun readLine(input: InputStream): String {
    val buffer = ByteArrayOutputStream()
    val chunk = ByteArray(16 * 1024)
    while (true) {
        val n = input.read(chunk)
        if (n < 0) break
        val newline = (0 until n).firstOrNull { chunk[it] == '\n'.code.toByte() }
        if (newline != null) {
            buffer.write(chunk, 0, newline)
            return buffer.toString(Charsets.UTF_8.name())
        }
        buffer.write(chunk, 0, n)
        if (buffer.size() > MAX_LINE_BYTES) throw IOException("line too long")
    }
    throw IOException("connection closed before end of line")
}

class TcpTransport(private val connectTimeoutMs: Int = 3_000, private val readTimeoutMs: Int = 15_000) : Transport {
    override fun exchange(to: PeerAddress, request: Request): Response {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(to.host, to.port), connectTimeoutMs)
                socket.soTimeout = readTimeoutMs
                val line = MagletJson.encodeToString(Request.serializer(), request) + "\n"
                socket.getOutputStream().apply { write(line.toByteArray(Charsets.UTF_8)); flush() }
                return MagletJson.decodeFromString(Response.serializer(), readLine(socket.getInputStream()))
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            // Bad JSON, bad address and the like are all just "could not talk to them".
            throw IOException(e)
        }
    }
}

/**
 * Listens on a port chosen by the system and answers each connection with [handler].
 * Each connection is served inside [around], so the caller can do something for
 * exactly as long as there is work in hand (on Android: keep the CPU awake).
 */
class TcpServer(
    private val handler: (Request, remoteHost: String) -> Response,
    private val around: (() -> Unit) -> Unit = { it() },
) {
    private val socket = ServerSocket(0)
    private val workers: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "maglet-server").apply { isDaemon = true }
    }
    val port: Int get() = socket.localPort

    fun start() {
        workers.execute {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                workers.execute { around { serve(client) } }
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.use {
                it.soTimeout = 15_000
                val request = MagletJson.decodeFromString(Request.serializer(), readLine(it.getInputStream()))
                val response = handler(request, it.inetAddress.hostAddress ?: return)
                val line = MagletJson.encodeToString(Response.serializer(), response) + "\n"
                it.getOutputStream().apply { write(line.toByteArray(Charsets.UTF_8)); flush() }
            }
        } catch (e: Exception) {
            // A broken or malicious connection is simply dropped.
        }
    }

    fun stop() {
        runCatching { socket.close() }
        workers.shutdownNow()
    }
}

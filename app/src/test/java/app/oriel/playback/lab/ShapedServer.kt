package app.oriel.playback.lab

import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * A network to play over. Times are milliseconds since the server started.
 *
 * @param rate the line's speed in bits per second, shared by every connection; 0 is silence.
 * @param latencyMs the wait before each answer begins.
 * @param resetAt when every open connection is reset, as when Wi-Fi drops and mobile data takes over.
 * @param silentAfterMs how long the nth connection lives before it goes silent for good without closing; null never.
 */
class Net(
    val name: String,
    val rate: (Long) -> Long,
    val latencyMs: (Long) -> Long = { 20 },
    val resetAt: Long? = null,
    val audioPauseMs: Long = 0,
    val silentAfterMs: (Int) -> Long? = { null },
)

/** Serves [InventedMedia] over HTTP on loopback, as slowly and as unreliably as [net] says. */
class ShapedServer(private val net: Net, private val segments: Int) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val started = System.nanoTime()
    private val open = CopyOnWriteArrayList<Socket>()
    private val files = HashMap<String, Blob>()
    @Volatile private var closed = false
    private var connections = 0

    val port: Int get() = server.localPort
    val sent = AtomicLong()
    fun now(): Long = (System.nanoTime() - started) / 1_000_000

    // The line: a bucket every connection draws from, refilled at the current rate.
    private var tokens = 0.0
    private var refilled = 0L

    private fun take(want: Int): Int = synchronized(this) {
        val now = now()
        val rate = net.rate(now)
        tokens = minOf(tokens + rate / 8.0 * (now - refilled) / 1000.0, maxOf(rate / 8.0 * 0.05, 1500.0))
        refilled = now
        if (rate <= 0) tokens = 0.0
        val n = minOf(want.toDouble(), tokens).toInt()
        tokens -= n
        n
    }

    init {
        thread(isDaemon = true, name = "lab-accept") {
            while (!closed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                open += socket
                val n = connections++
                thread(isDaemon = true, name = "lab-conn-$n") { runCatching { serve(socket, net.silentAfterMs(n)?.let { now() + it }) }; open -= socket; runCatching { socket.close() } }
            }
        }
        net.resetAt?.let { at ->
            thread(isDaemon = true, name = "lab-reset") {
                while (!closed && now() < at) Thread.sleep(20)
                open.forEach { runCatching { it.setSoLinger(true, 0); it.close() } }
            }
        }
    }

    private fun blob(path: String): Blob? = synchronized(files) {
        files.getOrPut(path) {
            val parts = path.trim('/').split('/')
            fun rung(height: String) = InventedMedia.LADDER.firstOrNull { it.height == height.toIntOrNull() }
            when {
                path == "/master.m3u8" -> Blob(listOf(InventedMedia.master().toByteArray()))
                path == "/audio.mp4" -> InventedMedia.audioFile(segments)
                parts.size == 2 && parts[0] == "av" -> InventedMedia.file(rung(parts[1].removeSuffix(".mp4")) ?: return null, segments)
                parts.size == 3 && parts[0] == "v" -> {
                    val rung = rung(parts[1]) ?: return null
                    when (parts[2]) {
                        "index.m3u8" -> Blob(listOf(InventedMedia.playlist(segments).toByteArray()))
                        "init.mp4" -> Blob(listOf(InventedMedia.init(rung)))
                        else -> InventedMedia.segment(rung, parts[2].removeSuffix(".m4s").toIntOrNull() ?: return null)
                    }
                }
                else -> return null
            }
        }
    }

    private fun serve(socket: Socket, silentAt: Long?) {
        socket.tcpNoDelay = true
        socket.sendBufferSize = 16 * 1024
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        while (!closed) {
            val request = readHead(input) ?: return
            val path = request.first().split(' ').getOrNull(1)?.substringBefore('?') ?: return
            val range = request.firstOrNull { it.startsWith("range:", ignoreCase = true) }?.substringAfter('=')?.trim()
            pause(net.latencyMs(now()), silentAt)
            val blob = blob(path)
            if (blob == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                continue
            }
            val from = range?.substringBefore('-')?.toLongOrNull() ?: 0L
            val to = range?.substringAfter('-')?.toLongOrNull()?.let { minOf(it + 1, blob.size) } ?: blob.size
            val status = if (range != null) "206 Partial Content\r\nContent-Range: bytes $from-${to - 1}/${blob.size}" else "200 OK"
            write(out, "HTTP/1.1 $status\r\nContent-Length: ${to - from}\r\nAccept-Ranges: bytes\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray(), silentAt)
            val buffer = ByteArray(4096)
            var at = from
            while (at < to) {
                val n = blob.read(at, buffer, minOf(buffer.size.toLong(), to - at).toInt())
                write(out, if (n == buffer.size) buffer else buffer.copyOf(n), silentAt)
                at += n
                if (path == "/audio.mp4" && net.audioPauseMs > 0) pause(net.audioPauseMs, silentAt)
            }
        }
    }

    private fun pause(ms: Long, silentAt: Long?) {
        val until = now() + ms
        while (now() < until) { hush(silentAt); Thread.sleep(5) }
    }

    /** Never returns once this connection has gone silent. */
    private fun hush(silentAt: Long?) {
        while (silentAt != null && now() >= silentAt && !closed) Thread.sleep(50)
    }

    private fun write(out: OutputStream, bytes: ByteArray, silentAt: Long?) {
        var done = 0
        while (done < bytes.size) {
            if (closed) throw java.io.IOException("closed")
            hush(silentAt)
            val n = take(bytes.size - done)
            if (n == 0) { Thread.sleep(4); continue }
            out.write(bytes, done, n)
            out.flush()
            sent.addAndGet(n.toLong())
            done += n
        }
    }

    private fun readHead(input: BufferedInputStream): List<String>? {
        val lines = ArrayList<String>()
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) {
                if (line.isEmpty()) return lines.takeIf { it.isNotEmpty() }
                lines += line.toString()
                line.clear()
            } else if (c != '\r'.code) line.append(c.toChar())
        }
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        open.forEach { runCatching { it.close() } }
    }
}

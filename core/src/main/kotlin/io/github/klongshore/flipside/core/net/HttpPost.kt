package io.github.klongshore.flipside.core.net

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Everything was sent, but the answer never came. The other side may well be working on it. */
class AnswerLost(cause: IOException) : IOException("No answer after everything was sent", cause)

class HttpStatusException(val status: Int, reason: String) : IOException("HTTP $status $reason")

/**
 * A single HTTP/1.1 exchange over a plain socket.
 *
 * The platform clients may quietly send a POST again after a dropped connection, which for a print
 * job means printing it twice. This one never does. It also reads an answer that arrives while the
 * job is still being sent: a printer can turn a job down early, or accept it and go on reading.
 */
class HttpPost(
    private val host: String,
    private val port: Int,
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 30_000,
) : Closeable {
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false

    /** Sends [head] and then whatever [document] writes, and returns the body of the answer. */
    fun send(
        path: String, contentType: String, head: ByteArray,
        /** Looks at an answer that came early and says whether to go on sending. */
        goOnAfter: (ByteArray) -> Boolean = { false },
        document: ((OutputStream) -> Unit)? = null,
    ): InputStream {
        val s = Socket()
        socket = s
        if (closed) throw IOException("Cancelled")
        s.use {
            s.connect(InetSocketAddress(host, port), connectTimeoutMs)
            s.soTimeout = readTimeoutMs
            s.tcpNoDelay = true
            val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
            val input = BufferedInputStream(s.getInputStream())
            val request = StringBuilder("POST $path HTTP/1.1\r\nHost: ${hostHeader()}\r\nUser-Agent: FlipsidePrint\r\nConnection: close\r\nContent-Type: $contentType\r\n")
            if (document != null) request.append("Transfer-Encoding: chunked\r\n")
            else request.append("Content-Length: ${head.size}\r\n")
            out.write(request.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
            if (document == null) {
                out.write(head)
                out.flush()
            } else {
                var early: ByteArray? = null
                val chunks = ChunkedOutput(out) {
                    if (early == null && input.available() > 0 && !skipInterim(input)) {
                        val answer = readAnswer(input).readBytes()
                        early = answer
                        if (!goOnAfter(answer)) throw EarlyAnswer()
                    }
                }
                try {
                    chunks.write(head)
                    document(chunks)
                    chunks.finish()
                } catch (_: EarlyAnswer) {
                    // The rest of the document isn't wanted.
                } catch (e: HttpStatusException) {
                    throw e
                } catch (e: IOException) {
                    // The printer may have answered and hung up in the middle of the job.
                    if (closed) throw e
                    s.soTimeout = 2_000
                    return try { readAnswer(input) } catch (h: HttpStatusException) { throw h } catch (_: IOException) { throw e }
                }
                // The printer answers a job once it has taken all of it, which can be after the last page.
                early?.let { return ByteArrayInputStream(it) }
                s.soTimeout = maxOf(readTimeoutMs, 120_000)
                return try { readAnswer(input) } catch (e: HttpStatusException) { throw e } catch (e: IOException) { if (closed) throw e else throw AnswerLost(e) }
            }
            return readAnswer(input)
        }
    }

    private fun hostHeader() = (if (':' in host) "[$host]" else host) + ":$port"

    /** Takes a "100 Continue" out of the way. Returns false when a real answer is waiting instead. */
    private fun skipInterim(input: BufferedInputStream): Boolean {
        input.mark(4_096)
        val interim = readLine(input)?.split(' ')?.getOrNull(1)?.startsWith("1") == true
        if (!interim) { input.reset(); return false }
        while (!readLine(input).isNullOrEmpty()) Unit
        return true
    }

    private fun readAnswer(input: InputStream): InputStream {
        while (true) {
            val statusLine = readLine(input) ?: throw EOFException("The printer closed the connection without an answer")
            val parts = statusLine.split(' ', limit = 3)
            val status = parts.getOrNull(1)?.toIntOrNull() ?: throw IOException("Not an HTTP answer")
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
            }
            if (status in 100..199) continue
            if (status != 200) throw HttpStatusException(status, parts.getOrElse(2) { "" })
            val body = when {
                headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> readChunked(input)
                headers["content-length"] != null -> readExactly(input, headers.getValue("content-length").toIntOrNull() ?: 0)
                else -> input.readBytes()
            }
            return ByteArrayInputStream(body)
        }
    }

    private fun readChunked(input: InputStream): ByteArray {
        val all = ByteArrayOutputStream()
        while (true) {
            val size = readLine(input)?.substringBefore(';')?.trim()?.toIntOrNull(16) ?: throw EOFException("Answer was cut off")
            if (size == 0) {
                while (!readLine(input).isNullOrEmpty()) Unit
                return all.toByteArray()
            }
            all.write(readExactly(input, size))
            readLine(input)
        }
    }

    private fun readExactly(input: InputStream, size: Int): ByteArray {
        if (size !in 0..MAX_BODY) throw IOException("Answer is too large")
        val bytes = ByteArray(size)
        var at = 0
        while (at < size) {
            val n = input.read(bytes, at, size - at)
            if (n < 0) throw EOFException("Answer was cut off")
            at += n
        }
        return bytes
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (line.isEmpty()) null else line.toString()
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            if (line.length > 16_384) throw IOException("Answer header is too long")
            line.append(c.toChar())
        }
    }

    /** Safe to call from another thread; stops a transfer in progress. */
    override fun close() {
        closed = true
        try { socket?.close() } catch (_: IOException) {}
    }

    private class EarlyAnswer : IOException()

    private class ChunkedOutput(private val out: OutputStream, private val lookForAnswer: () -> Unit) : OutputStream() {
        private val buffer = ByteArray(32 * 1024)
        private var used = 0

        override fun write(b: Int) {
            if (used == buffer.size) sendChunk()
            buffer[used++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var at = off
            var left = len
            while (left > 0) {
                if (used == buffer.size) sendChunk()
                val n = minOf(left, buffer.size - used)
                System.arraycopy(b, at, buffer, used, n)
                used += n; at += n; left -= n
            }
        }

        override fun flush() { sendChunk(); out.flush() }

        private fun sendChunk() {
            if (used == 0) return
            lookForAnswer()
            out.write("${Integer.toHexString(used)}\r\n".toByteArray())
            out.write(buffer, 0, used)
            out.write("\r\n".toByteArray())
            used = 0
        }

        fun finish() {
            sendChunk()
            out.write("0\r\n\r\n".toByteArray())
            out.flush()
        }
    }

    private companion object { const val MAX_BODY = 16 * 1024 * 1024 }
}

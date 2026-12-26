package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.net.*
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class HttpPostTest {
    private fun server(answer: (Socket) -> Unit): Int {
        val s = ServerSocket(0)
        thread(isDaemon = true) { s.accept().use { answer(it) }; s.close() }
        return s.localPort
    }
    private fun Socket.say(text: String) = getOutputStream().run { write(text.toByteArray()); flush() }
    private fun Socket.readUntil(end: String): String { val all = StringBuilder(); while (!all.endsWith(end)) { val c = getInputStream().read(); if (c < 0) break; all.append(c.toChar()) }; return all.toString() }
    private fun big(out: java.io.OutputStream) = repeat(200) { out.write(ByteArray(10_000) { 65 }); Thread.sleep(2) }

    @Test fun continueInTheMiddle_sent_isSkippedAndDocumentIsWhole() {
        var received = ""
        val port = server { s -> s.readUntil("\r\n\r\n"); s.say("HTTP/1.1 100 Continue\r\n\r\n"); received = s.readUntil("0\r\n\r\n"); s.say("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok") }
        assertEquals("ok", String(HttpPost("127.0.0.1", port).send("/", "a/b", ByteArray(3), document = ::big).readBytes()))
        assertEquals(2_000_000, received.count { it == 'A' })
    }

    @Test fun earlyYes_received_restIsStillSent() {
        @Suppress("VARIABLE_WITH_REDUNDANT_INITIALIZER") var received = ""
        val port = server { s -> s.readUntil("\r\n\r\n"); s.say("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nyes"); received = s.readUntil("0\r\n\r\n") }
        assertEquals("yes", String(HttpPost("127.0.0.1", port).send("/", "a/b", ByteArray(3), goOnAfter = { true }, document = ::big).readBytes()))
        for (i in 1..200) if (received.isEmpty()) Thread.sleep(50)
        assertEquals(2_000_000, received.count { it == 'A' })
    }

    @Test fun earlyNo_received_stopsSending() {
        val port = server { s -> s.readUntil("\r\n\r\n"); s.say("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nno"); s.readUntil("0\r\n\r\n") }
        var wrote = 0
        val answer = HttpPost("127.0.0.1", port).send("/", "a/b", ByteArray(3), goOnAfter = { false }) { out -> repeat(500) { out.write(ByteArray(10_000)); wrote++; Thread.sleep(2) } }
        assertEquals("no", String(answer.readBytes())); assertTrue(wrote < 500)
    }

    @Test fun hangsUpAfterWholeDocument_reportsLostAnswer() {
        val port = server { s -> s.readUntil("0\r\n\r\n") }
        assertThrows(AnswerLost::class.java) { HttpPost("127.0.0.1", port).send("/", "a/b", ByteArray(3)) { it.write(1) } }
    }

    @Test fun hangsUpInTheMiddle_isAnOrdinaryFailure() {
        val port = server { s -> s.readUntil("\r\n\r\n"); s.setSoLinger(true, 0) }
        val e = assertThrows(java.io.IOException::class.java) { HttpPost("127.0.0.1", port).send("/", "a/b", ByteArray(3), document = ::big) }
        assertFalse(e is AnswerLost)
    }

    @Test fun errorStatus_received_isThrown() {
        val port = server { s -> s.readUntil("\r\n\r\n"); s.say("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n") }
        assertEquals(404, assertThrows(HttpStatusException::class.java) { HttpPost("127.0.0.1", port).send("/", "a/b", ByteArray(3)) }.status)
    }
}

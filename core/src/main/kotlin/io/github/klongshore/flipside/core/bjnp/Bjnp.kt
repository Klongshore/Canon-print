package io.github.klongshore.flipside.core.bjnp

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/** The two halves of the machine this app talks to. Each has its own port. */
enum class BjnpDevice(val type: Int, val port: Int) { PRINTER(1, 8611), SCANNER(2, 8612) }

internal object BjnpCommand {
    const val DISCOVER = 0x01
    const val OPEN = 0x10
    const val CLOSE = 0x11
    const val STATUS = 0x20
    const val READ = 0x20
    const val WRITE = 0x21
    const val IDENTITY = 0x30
}

internal class BjnpPacket(val device: Int, val command: Int, val sequence: Int, val session: Int, val payload: ByteArray) {
    fun encode(): ByteArray = ByteBuffer.allocate(HEADER + payload.size)
        .put("BJNP".toByteArray()).put(device.toByte()).put(command.toByte()).putShort(0)
        .putShort(sequence.toShort()).putShort(session.toShort()).putInt(payload.size).put(payload).array()

    companion object {
        const val HEADER = 16

        /** Reads the fixed part and returns it with the length of what follows. */
        fun header(bytes: ByteArray): Pair<BjnpPacket, Int> {
            val b = ByteBuffer.wrap(bytes)
            if (bytes.size < HEADER || String(bytes, 0, 4, Charsets.US_ASCII) != "BJNP") throw IOException("Not a Canon network answer")
            val packet = BjnpPacket(bytes[4].toInt() and 255, bytes[5].toInt() and 255, b.getShort(8).toInt() and 0xffff, b.getShort(10).toInt() and 0xffff, ByteArray(0))
            return packet to b.getInt(12)
        }

        fun decode(bytes: ByteArray, size: Int): BjnpPacket {
            val (h, length) = header(bytes)
            if (length < 0 || HEADER + length > size) throw IOException("Canon network answer was cut off")
            return BjnpPacket(h.device, h.command, h.sequence, h.session, bytes.copyOfRange(HEADER, HEADER + length))
        }
    }
}

/** Canon's own network protocol: identity and status questions over UDP. */
open class BjnpClient(val host: String, private val portOffset: Int = 0, private val timeoutMs: Int = 2_000, private val tries: Int = 3) {
    private var next = 0

    @Synchronized
    internal fun takeSequence(): Int = next.also { next = (next + 1) and 0xffff }

    internal fun ask(device: BjnpDevice, command: Int, payload: ByteArray = ByteArray(0), session: Int = 0): BjnpPacket {
        val sequence = takeSequence()
        val request = BjnpPacket(device.type, command, sequence, session, payload).encode()
        DatagramSocket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName(host), device.port + portOffset))
            val buffer = ByteArray(65_535)
            repeat(tries) {
                socket.send(DatagramPacket(request, request.size))
                val until = System.nanoTime() + timeoutMs * 1_000_000L
                while (true) {
                    val left = (until - System.nanoTime()) / 1_000_000
                    if (left <= 0) break
                    socket.soTimeout = left.toInt().coerceAtLeast(1)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) } catch (_: SocketTimeoutException) { break }
                    val answer = try { BjnpPacket.decode(buffer, packet.length) } catch (_: IOException) { continue }
                    if (answer.sequence == sequence && answer.command == command && answer.device and 0x80 != 0) return answer
                }
            }
        }
        throw SocketTimeoutException("No answer from $host")
    }

    /** The machine's description of itself, such as MDL for the model. */
    open fun identity(device: BjnpDevice): Map<String, String> = parseTags(withLength(ask(device, BjnpCommand.IDENTITY).payload))

    /** The printer's status text exactly as it came. */
    open fun statusText(): String {
        val payload = ask(BjnpDevice.PRINTER, BjnpCommand.STATUS).payload
        return if (String(payload, 0, minOf(5, payload.size), Charsets.UTF_8) == "<?xml") String(payload, Charsets.UTF_8) else withLength(payload)
    }

    private fun withLength(payload: ByteArray): String {
        if (payload.size < 2) return ""
        val length = ((payload[0].toInt() and 255) shl 8) or (payload[1].toInt() and 255)
        return String(payload, 2, (length - 2).coerceIn(0, payload.size - 2), Charsets.UTF_8)
    }

    companion object {
        fun parseTags(text: String): Map<String, String> = text.trimEnd('\u0000').split(';')
            .filter { ':' in it }.associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }

        /** Calls out on every network this device is on and returns the addresses that answer. */
        fun discover(device: BjnpDevice = BjnpDevice.PRINTER, waitMs: Int = 1_500, portOffset: Int = 0): List<String> {
            val request = BjnpPacket(device.type, BjnpCommand.DISCOVER, 0, 0, ByteArray(0)).encode()
            val found = LinkedHashSet<String>()
            val targets = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.interfaceAddresses }.mapNotNull { a -> a.broadcast?.takeIf { a.address is Inet4Address } }
            if (targets.isEmpty()) return emptyList()
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                // Some machines only answer the port they are called from, so use theirs when it's free.
                try { socket.bind(InetSocketAddress(device.port + portOffset)) } catch (_: IOException) { socket.bind(InetSocketAddress(0)) }
                socket.broadcast = true
                repeat(2) {
                    for (target in targets) runCatching { socket.send(DatagramPacket(request, request.size, target, device.port + portOffset)) }
                }
                val buffer = ByteArray(2_048)
                val until = System.nanoTime() + waitMs * 1_000_000L
                while (true) {
                    val left = (until - System.nanoTime()) / 1_000_000
                    if (left <= 0) break
                    socket.soTimeout = left.toInt().coerceAtLeast(1)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) } catch (_: SocketTimeoutException) { break }
                    val answer = runCatching { BjnpPacket.decode(buffer, packet.length) }.getOrNull() ?: continue
                    if (answer.device and 0x80 != 0 && answer.command == BjnpCommand.DISCOVER) packet.address.hostAddress?.let { found += it }
                }
            }
            return found.toList()
        }
    }
}

/** An open conversation with the scanner: one session over UDP and one TCP connection for the data. */
internal class BjnpSession(private val client: BjnpClient, private val host: String, private val portOffset: Int, private val timeoutMs: Int = 20_000) : Closeable {
    private val device = BjnpDevice.SCANNER
    private val session: Int = client.ask(device, BjnpCommand.OPEN, openingPayload()).session
    private val socket: Socket
    private val input: DataInputStream

    init {
        try {
            socket = connect()
            input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
        } catch (e: IOException) {
            endSession()
            throw e
        }
    }

    private fun openingPayload(): ByteArray {
        val payload = ByteArray(392)
        fun put(text: String, at: Int, size: Int) {
            val bytes = text.take(size / 2 - 1).toByteArray(Charsets.UTF_16BE)
            bytes.copyInto(payload, at)
        }
        put("Android", 8, 64)
        put("Flipside Print", 72, 64)
        put("Scan", 136, 256)
        return payload
    }

    private fun connect(): Socket {
        var last: IOException? = null
        repeat(20) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.soTimeout = timeoutMs
                s.connect(InetSocketAddress(host, device.port + portOffset), 5_000)
                return s
            } catch (e: java.net.ConnectException) {
                s.close(); last = e
                Thread.sleep(100)
            } catch (e: IOException) {
                s.close(); throw e
            }
        }
        throw last ?: IOException("Can't connect")
    }

    private fun exchange(command: Int, payload: ByteArray): ByteArray {
        val sequence = client.takeSequence()
        socket.getOutputStream().run { write(BjnpPacket(device.type, command, sequence, session, payload).encode()); flush() }
        val head = ByteArray(BjnpPacket.HEADER)
        input.readFully(head)
        val (packet, length) = BjnpPacket.header(head)
        if (packet.command != command || packet.sequence != sequence) throw IOException("The scanner's answers are out of step")
        if (length !in 0..MAX_PIECE) throw IOException("The scanner sent an impossible length")
        return ByteArray(length).also { input.readFully(it) }
    }

    /** Sends one whole scanner command. */
    fun write(command: ByteArray) {
        val answer = exchange(BjnpCommand.WRITE, command)
        val taken = if (answer.size == 4) ByteBuffer.wrap(answer).int else -1
        if (taken != command.size) throw IOException("The scanner didn't take the command")
    }

    /**
     * Fetches the next piece of the current answer. The scanner stays silent when there's nothing
     * left, so callers must know from what they have read whether more is coming.
     */
    fun read(): ByteArray = exchange(BjnpCommand.READ, ByteArray(0))

    private fun endSession() { try { client.ask(device, BjnpCommand.CLOSE, session = session) } catch (_: IOException) {} }

    override fun close() {
        endSession()
        try { socket.close() } catch (_: IOException) {}
    }

    private companion object { const val MAX_PIECE = 4 * 1024 * 1024 }
}

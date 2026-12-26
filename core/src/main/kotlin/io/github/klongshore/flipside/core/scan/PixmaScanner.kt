package io.github.klongshore.flipside.core.scan

import io.github.klongshore.flipside.core.bjnp.BjnpClient
import io.github.klongshore.flipside.core.bjnp.BjnpSession
import io.github.klongshore.flipside.core.layout.Duplex
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.pow

class ScanCancelled(message: String = "The scan was cancelled") : IOException(message)
class ScannerBusy(message: String) : IOException(message)
class FeederEmpty : IOException("There's no paper in the feeder")

/**
 * Runs scans on the MX920 over Canon's network protocol. Written from a description of what travels
 * over the wire (docs/scan-protocol.md), and checked only against a pretend scanner.
 */
class PixmaScanner(
    private val host: String,
    private val portOffset: Int = 0,
    /** Opens a new connection for every page after the first, the way other software does it. */
    private val reconnectBetweenPages: Boolean = true,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    @Volatile private var cancelled = false
    private val client = BjnpClient(host, portOffset)
    private var session: BjnpSession? = null

    fun cancel() { cancelled = true }

    /** Scans one page from the glass, or everything in the feeder, and returns the number of pages. */
    fun scan(wanted: ScanSettings, sink: ScanSink): Int {
        val settings = wanted.checked()
        connect()
        var started = false
        try {
            startJob { started = true }
            // With an empty feeder there is nothing to scan, so look before anything moves.
            if (settings.source.isFeeder) waitForPaper(settings)
            begin()
            repeat(3) { plain(GAMMA, gammaTable()) }
            var page = 0
            while (true) {
                val last = scanPage(settings, page, sink)
                page++
                if (!settings.source.isFeeder || last || page >= MAX_PAGES) break
                val isBack = settings.source == ScanSource.FEEDER_BOTH_SIDES && page % 2 == 1
                pause(1_000)
                if (reconnectBetweenPages) { disconnect(); connect() }
                // The feeder's own answer can't be trusted between the front and back of one sheet.
                if (!paperWaiting(settings) && !isBack) break
            }
            return page
        } finally {
            // The scanner stops answering later scans when a job isn't closed properly.
            if (started) endJob()
            disconnect()
        }
    }

    private fun connect() { session = BjnpSession(client, host, portOffset) }
    private fun disconnect() { session?.close(); session = null }
    private fun open() = session ?: throw IOException("The scanner is not connected")

    // ---- jobs ----

    /** [accepted] is told as soon as there is a job that has to be closed again. */
    private fun startJob(accepted: () -> Unit) {
        var answer = xml(START_JOB)
        if (!isOk(answer) && "PCScanning" in answer) {
            // An earlier scan was never closed. Close it now and try once more.
            endJob()
            answer = xml(START_JOB)
        }
        if (!isOk(answer)) throw when {
            "DeviceBusy" in answer -> ScannerBusy("The scanner is busy or not ready. Check its screen.")
            "ScannerCarriageLockError" in answer -> IOException("The scanner's lamp unit is locked.")
            "DeviceCheckError" in answer -> IOException("The printer reports a fault. Check its screen.")
            else -> ScannerBusy("The scanner didn't accept the scan. Check its screen.")
        }
        accepted()
        xml(MODE_SHIFT)
    }

    private fun begin() {
        repeat(10) {
            checkCancelled()
            if (status(command(BEGIN)) == OK) return
            pause(1_000)
        }
        status(command(ABORT))
        pause(500)
        if (status(command(BEGIN)) != OK) throw ScannerBusy("The scanner is busy.")
    }

    private fun endJob() {
        try {
            if (session == null) connect()
            command(ABORT)
            xml(END_JOB)
        } catch (_: IOException) {
            // The connection may have broken in the middle of an answer; a new one can still close the job.
            try {
                disconnect(); connect()
                command(ABORT)
                xml(END_JOB)
            } catch (_: IOException) {}
        }
    }

    private fun waitForPaper(settings: ScanSettings) {
        repeat(3) {
            checkCancelled()
            if (paperWaiting(settings)) return
            pause(1_000)
        }
        throw FeederEmpty()
    }

    private fun paperWaiting(settings: ScanSettings): Boolean {
        val answer = command(FEEDER, wanted = 16)
        if (status(answer) != OK || answer.size < 8 + 3) return false
        return answer[9].toInt() == 0 || settings.source == ScanSource.FEEDER_BOTH_SIDES && answer[10].toInt() == 0
    }

    // ---- one page ----

    /** Returns true when the scanner says this was the last page. */
    private fun scanPage(settings: ScanSettings, index: Int, sink: ScanSink): Boolean {
        val width = settings.size.width * settings.dpi / 2540
        val rows = settings.size.height * settings.dpi / 2540
        val channels = if (settings.color == ScanColor.COLOR) 3 else 1
        val sentWidth = (width + 31) / 32 * 32
        plain(PARAMETERS, parameters(settings, sentWidth, rows, calibrate = index == 0))
        plain(START_PAGE, null)
        waitUntilReady()

        sink.startPage(index, width, rows, channels)
        val row = ByteArray(sentWidth * channels)
        val kept = ByteArray(width * channels)
        var filled = 0
        var done = 0
        var flags = 0
        while (true) {
            // A cancel has to wait for the end of a block: an answer can't be left half read.
            checkCancelled()
            val block = readBlock(small = flags and NO_MORE_DATA != 0)
            flags = block.flags
            var at = 0
            while (at < block.data.size) {
                val n = minOf(row.size - filled, block.data.size - at)
                System.arraycopy(block.data, at, row, filled, n)
                filled += n; at += n
                if (filled == row.size) {
                    filled = 0
                    if (done < rows) { System.arraycopy(row, 0, kept, 0, kept.size); sink.row(kept); done++ }
                }
            }
            if (flags and END_OF_PAGE != 0 && flags and NO_MORE_DATA != 0) break
            if (block.data.isEmpty()) sleep(10)
        }
        val back = settings.source == ScanSource.FEEDER_BOTH_SIDES && index % 2 == 1
        sink.endPage(done, upsideDown = back && settings.binding != Duplex.SHORT_EDGE)
        return flags and NO_MORE_PAPER != 0
    }

    private fun waitUntilReady() {
        repeat(120) {
            checkCancelled()
            val answer = command(READY, wanted = 8)
            when (status(answer)) {
                OK -> if (answer.size > 8 && answer[8].toInt() and 3 != 0) return
                BUSY -> Unit
                else -> fail(status(answer))
            }
            pause(1_000)
        }
        throw IOException("The scanner didn't get ready")
    }

    private class Block(val flags: Int, val data: ByteArray)

    private fun readBlock(small: Boolean): Block {
        open().write(request(IMAGE, null, if (small) 32 + 8 else MAX_BLOCK + 8))
        var bytes = ByteArray(0)
        fun more() { bytes += open().read() }
        while (bytes.size < 8) more()
        if (status(bytes) == BUSY) { pause(500); return Block(0, ByteArray(0)) }
        if (status(bytes) != OK) fail(status(bytes))
        while (bytes.size < 16) more()
        val length = ByteBuffer.wrap(bytes).getInt(12)
        if (length !in 0..MAX_BLOCK) throw IOException("The scanner sent an impossible length")
        val data = ByteArray(length)
        var have = minOf(length, bytes.size - 16)
        System.arraycopy(bytes, 16, data, 0, have)
        while (have < length) {
            val piece = open().read()
            if (piece.isEmpty()) sleep(10)
            val n = minOf(piece.size, length - have)
            System.arraycopy(piece, 0, data, have, n)
            have += n
        }
        return Block(bytes[8].toInt() and 255, data)
    }

    private fun fail(status: Int): Nothing = throw when (status) {
        FAILED -> ScanCancelled("The scan was stopped at the printer.")
        BUSY -> ScannerBusy("The scanner is busy.")
        else -> IOException("The scanner sent an answer this app doesn't know (%04x).".format(status))
    }

    // ---- commands ----

    /** Sends a command that has nothing to say back beyond whether it worked. */
    private fun plain(opcode: Int, payload: ByteArray?) {
        val status = status(command(opcode, payload))
        if (status != OK) fail(status)
    }

    /** [wanted] is the number of data bytes to ask back, checksum included. */
    private fun command(opcode: Int, payload: ByteArray? = null, wanted: Int = 0): ByteArray {
        open().write(request(opcode, payload, wanted))
        var answer = open().read()
        while (answer.size < 8 || status(answer) == OK && answer.size < 8 + wanted) answer += open().read()
        return answer
    }

    private fun request(opcode: Int, payload: ByteArray?, wanted: Int): ByteArray =
        ByteBuffer.allocate(16 + (payload?.size ?: 0)).putShort(opcode.toShort()).position(12).let { it as ByteBuffer }
            .putInt(payload?.size ?: wanted).apply { if (payload != null) put(payload) }.array()

    private fun xml(text: String): String {
        open().write(text.toByteArray())
        var answer = open().read()
        while (!String(answer, Charsets.UTF_8).trimEnd('\u0000', '\n', '\r', ' ').endsWith("cmd>")) answer += open().read()
        return String(answer, Charsets.UTF_8)
    }

    private fun isOk(xml: String) = Regex("""<(?:\w+:)?response>\s*OK\s*<""").containsMatchIn(xml)

    private fun status(answer: ByteArray) = ((answer[0].toInt() and 255) shl 8) or (answer[1].toInt() and 255)

    private fun pause(ms: Long) {
        var left = ms
        while (left > 0 && !cancelled) { val step = minOf(left, 200); sleep(step); left -= step }
    }

    private fun checkCancelled() { if (cancelled) throw ScanCancelled() }

    companion object {
        private const val BEGIN = 0xdb20
        private const val GAMMA = 0xee20
        private const val PARAMETERS = 0xd820
        private const val START_PAGE = 0xd920
        private const val READY = 0xda20
        private const val FEEDER = 0xf320
        private const val IMAGE = 0xd420
        private const val ABORT = 0xef20

        private const val OK = 0x0606
        private const val BUSY = 0x1414
        private const val FAILED = 0x1515

        private const val END_OF_PAGE = 0x08
        private const val NO_MORE_PAPER = 0x10
        private const val NO_MORE_DATA = 0x20
        private const val MAX_BLOCK = 0x80000
        private const val MAX_PAGES = 200

        private const val XML = """<?xml version="1.0" encoding="utf-8" ?>"""
        private const val NS = """xmlns:ivec="http://www.canon.com/ns/cmd/2008/07/common/""""
        internal const val START_JOB = """$XML<cmd $NS><ivec:contents><ivec:operation>StartJob</ivec:operation><ivec:param_set servicetype="scan"><ivec:jobID>00000001</ivec:jobID><ivec:bidi>1</ivec:bidi></ivec:param_set></ivec:contents></cmd>"""
        internal const val MODE_SHIFT = """$XML<cmd $NS xmlns:vcn="http://www.canon.com/ns/cmd/2008/07/canon/"><ivec:contents><ivec:operation>VendorCmd</ivec:operation><ivec:param_set servicetype="scan"><ivec:jobID>00000001</ivec:jobID><vcn:ijoperation>ModeShift</vcn:ijoperation><vcn:ijmode>1</vcn:ijmode></ivec:param_set></ivec:contents></cmd>"""
        internal const val END_JOB = """$XML<cmd $NS><ivec:contents><ivec:operation>EndJob</ivec:operation><ivec:param_set servicetype="scan"><ivec:jobID>00000001</ivec:jobID></ivec:param_set></ivec:contents></cmd>"""

        /** Sets the last byte so that all of them add up to a multiple of 256. */
        internal fun withChecksum(payload: ByteArray): ByteArray = payload.also { p ->
            var sum = 0
            for (i in 0 until p.size - 1) sum += p[i].toInt() and 255
            p[p.size - 1] = (-sum).toByte()
        }

        internal fun gammaTable(gamma: Double = 2.2): ByteArray {
            val b = ByteBuffer.allocate(2056).order(ByteOrder.LITTLE_ENDIAN)
            b.put(0x10).put(0).put(0x08).put(0x04)
            // The usual encoding stores gamma in 1/65536 steps; rounding the same way gives the same table.
            val g = (gamma * 65536).toInt() / 65536.0
            for (i in 0 until 1024) b.putShort(floor(65535.0 * (i / 1023.0).pow(1 / g) + 0.5).toInt().toShort())
            return withChecksum(b.array())
        }

        internal fun parameters(settings: ScanSettings, width: Int, rows: Int, calibrate: Boolean): ByteArray {
            val both = settings.source == ScanSource.FEEDER_BOTH_SIDES
            val color = settings.color == ScanColor.COLOR
            val b = ByteBuffer.allocate(56)
            b.put(if (settings.source.isFeeder) 2 else 1).put(1).put(if (both) 3 else 1).put(if (both) 3 else 0).put(0)
            b.put(if (calibrate) 1 else 0).putShort(0)
            b.putShort((settings.dpi or 0x8000).toShort()).putShort((settings.dpi or 0x8000).toShort())
            b.putInt(0).putInt(0).putInt(width).putInt(rows.coerceAtLeast(16))
            b.put(if (color) 8 else 4).put(if (color) 24 else 8)
            b.put(0).put(1).put(0xff.toByte()).put(0x81.toByte()).put(0).put(2).put(1)
            b.put(0x30, 1)
            return withChecksum(b.array())
        }

    }
}

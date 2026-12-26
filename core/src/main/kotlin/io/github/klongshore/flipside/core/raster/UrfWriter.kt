package io.github.klongshore.flipside.core.raster

import io.github.klongshore.flipside.core.layout.Duplex
import java.io.OutputStream

/**
 * Writes the page format AirPrint printers take ("URF"): an 8-byte name, a page count, and for each
 * page a 32-byte header followed by its rows, packed so that repeated rows and pixels cost little.
 */
class UrfWriter(private val out: OutputStream, pageCount: Int) {
    init {
        out.write("UNIRAST\u0000".toByteArray(Charsets.US_ASCII))
        writeInt(pageCount)
    }

    fun startPage(
        width: Int, height: Int, dpi: Int, color: Boolean, duplex: Duplex = Duplex.OFF,
        quality: Int = 0, mediaType: Int = 0, mediaPosition: Int = 0,
    ): Page {
        val header = ByteArray(12)
        header[0] = if (color) 24 else 8
        header[1] = if (color) 1 else 0 // sRGB, or gray with the same curve
        header[2] = when (duplex) { Duplex.OFF -> 1; Duplex.SHORT_EDGE -> 2; Duplex.LONG_EDGE -> 3 }.toByte()
        header[3] = quality.toByte()
        header[4] = mediaType.toByte()
        header[5] = mediaPosition.toByte()
        out.write(header)
        writeInt(width)
        writeInt(height)
        writeInt(dpi)
        writeInt(0)
        writeInt(0)
        return Page(width, height, if (color) 3 else 1)
    }

    private fun writeInt(v: Int) {
        out.write(v ushr 24); out.write(v ushr 16); out.write(v ushr 8); out.write(v)
    }

    inner class Page(private val width: Int, private val height: Int, private val bpp: Int) {
        private val stride = width * bpp
        private var previous = ByteArray(stride)
        private var repeats = 0 // how often `previous` occurs; 0 before the first row
        private var rows = 0
        private val packed = ByteArray(1 + stride + stride / bpp / 128 + 2 + width)

        /** Takes [count] whole rows from [data]. */
        fun writeRows(data: ByteArray, count: Int, offset: Int = 0) {
            for (r in 0 until count) {
                val at = offset + r * stride
                if (repeats in 1..255 && same(data, at)) {
                    repeats++
                } else {
                    flush()
                    System.arraycopy(data, at, previous, 0, stride)
                    repeats = 1
                }
            }
            rows += count
            check(rows <= height) { "Too many rows for the page" }
        }

        fun finish() {
            check(rows == height) { "Page has $rows of $height rows" }
            flush()
        }

        private fun same(data: ByteArray, at: Int): Boolean {
            for (i in 0 until stride) if (previous[i] != data[at + i]) return false
            return true
        }

        private fun flush() {
            if (repeats == 0) return
            out.write(repeats - 1)
            out.write(packed, 0, pack())
            repeats = 0
        }

        private fun samePixel(p: Int, q: Int): Boolean {
            for (i in 0 until bpp) if (previous[p + i] != previous[q + i]) return false
            return true
        }

        private fun pack(): Int {
            val row = previous
            var blankFrom = stride
            while (blankFrom > 0 && row[blankFrom - 1] == WHITE) blankFrom--
            blankFrom = (blankFrom + bpp - 1) / bpp * bpp
            var to = 0
            var at = 0
            while (at < blankFrom) {
                var end = at + bpp
                if (end < stride && samePixel(at, end)) {
                    var run = 2
                    end += bpp
                    while (run < 128 && end < stride && samePixel(at, end)) { run++; end += bpp }
                    packed[to++] = (run - 1).toByte()
                    for (i in 0 until bpp) packed[to++] = row[at + i]
                } else {
                    var run = 1
                    // Stop one pixel before the next repeat, so that it can be packed as one.
                    while (run < 128 && end < blankFrom && !(end + bpp < stride && samePixel(end, end + bpp))) { run++; end += bpp }
                    packed[to++] = if (run == 1) 0 else (257 - run).toByte()
                    System.arraycopy(row, at, packed, to, end - at)
                    to += end - at
                }
                at = end
            }
            if (at < stride) packed[to++] = REST_IS_WHITE
            return to
        }
    }

    private companion object {
        const val WHITE = (-1).toByte()
        const val REST_IS_WHITE = (-128).toByte()
    }
}

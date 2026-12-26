package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.raster.UrfWriter
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.Random

class UrfTest {
    private class Page(val header: ByteArray, val width: Int, val height: Int, val dpi: Int, val pixels: ByteArray)

    private fun decode(bytes: ByteArray): List<Page> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val magic = ByteArray(8).also { input.readFully(it) }
        assertEquals("UNIRAST\u0000", String(magic))
        val pages = List(input.readInt()) {
            val head = ByteArray(12).also { input.readFully(it) }
            val w = input.readInt(); val h = input.readInt(); val dpi = input.readInt()
            input.readInt(); input.readInt()
            val bpp = head[0] / 8
            val all = ByteArrayOutputStream()
            var y = 0
            while (y < h) {
                val repeat = input.readUnsignedByte() + 1
                val row = ByteArrayOutputStream()
                while (row.size() < w * bpp) {
                    val c = input.readUnsignedByte()
                    when {
                        c == 128 -> while (row.size() < w * bpp) row.write(255)
                        c < 128 -> { val p = ByteArray(bpp).also { input.readFully(it) }; repeat(c + 1) { row.write(p) } }
                        else -> row.write(ByteArray((257 - c) * bpp).also { input.readFully(it) })
                    }
                }
                assertEquals(w * bpp, row.size())
                repeat(repeat) { all.write(row.toByteArray()) }
                y += repeat
            }
            assertEquals(h, y)
            Page(head, w, h, dpi, all.toByteArray())
        }
        assertEquals("nothing after the last page", -1, input.read())
        return pages
    }

    private fun roundTrip(w: Int, h: Int, color: Boolean, pixels: ByteArray, strip: Int = 7): ByteArray {
        val out = ByteArrayOutputStream()
        val page = UrfWriter(out, 1).startPage(w, h, 600, color)
        val stride = w * if (color) 3 else 1
        var y = 0
        while (y < h) { val n = minOf(strip, h - y); page.writeRows(pixels, n, y * stride); y += n }
        page.finish()
        assertArrayEquals(pixels, decode(out.toByteArray()).single().pixels)
        return out.toByteArray()
    }

    @Test fun randomPixels_written_comeBackUnchanged() {
        val random = Random(1)
        for (color in listOf(true, false)) for (w in listOf(1, 2, 127, 128, 129, 300)) {
            roundTrip(w, 9, color, ByteArray(w * 9 * if (color) 3 else 1).also { random.nextBytes(it) })
        }
    }

    @Test fun mixedRunsAndNoise_written_comeBackUnchanged() {
        val random = Random(2)
        repeat(200) {
            val w = 1 + random.nextInt(400)
            val bpp = if (random.nextBoolean()) 3 else 1
            val pixels = ByteArray(w * 5 * bpp)
            var p = 0
            while (p < w * 5) {
                val run = 1 + random.nextInt(if (random.nextInt(4) == 0) 300 else 4)
                val value = ByteArray(bpp) { if (random.nextInt(3) == 0) -1 else random.nextInt(4).toByte() }
                repeat(run) { if (p < w * 5) { value.copyInto(pixels, p * bpp); p++ } }
            }
            roundTrip(w, 5, bpp == 3, pixels)
        }
    }

    @Test fun whitePage_written_packsToAFewBytes() {
        val size = roundTrip(5100, 600, true, ByteArray(5100 * 600 * 3) { -1 }, 256).size
        assertTrue("$size bytes", size < 60)
    }

    @Test fun moreThan256EqualRows_written_keepTheirNumber() {
        roundTrip(10, 700, false, ByteArray(7000) { 5 }, 256)
    }

    @Test fun twoSidedPages_written_carryTheMarkForTheirEdge() {
        val out = ByteArrayOutputStream()
        val writer = UrfWriter(out, 3)
        listOf(Duplex.OFF, Duplex.SHORT_EDGE, Duplex.LONG_EDGE).forEach {
            writer.startPage(4, 1, 600, false, it, 5, 1, 13).apply { writeRows(ByteArray(4), 1); finish() }
        }
        val pages = decode(out.toByteArray())
        assertEquals(listOf(1, 2, 3), pages.map { it.header[2].toInt() })
        assertEquals(listOf(5, 1, 13), pages[0].header.slice(3..5).map { it.toInt() })
        assertEquals(600, pages[0].dpi)
    }

    @Test(expected = IllegalStateException::class) fun missingRows_finished_fails() {
        UrfWriter(ByteArrayOutputStream(), 1).startPage(4, 2, 600, false).apply { writeRows(ByteArray(4), 1); finish() }
    }
}

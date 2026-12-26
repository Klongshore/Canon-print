package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.output.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs

class OutputTest {
    @get:Rule val folder = TemporaryFolder()

    private fun color(x: Int, y: Int, w: Int, h: Int) = intArrayOf(x * 255 / w, y * 255 / h, if ((x / 40 + y / 40) % 2 == 0) 220 else 40)

    private fun jpeg(w: Int, h: Int, channels: Int, quality: Int): BufferedImage {
        val out = ByteArrayOutputStream()
        val writer = JpegWriter(out, w, h, channels, quality, 300)
        val row = ByteArray(w * channels)
        for (y in 0 until h) {
            for (x in 0 until w) color(x, y, w, h).let { c -> for (i in 0 until channels) row[x * channels + i] = c[i].toByte() }
            writer.writeRow(row)
        }
        writer.finish()
        return ImageIO.read(out.toByteArray().inputStream())
    }

    private fun averageError(image: BufferedImage, channels: Int): Double {
        var sum = 0L
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val c = color(x, y, image.width, image.height)
            val raw = IntArray(image.raster.numBands).also { image.raster.getPixel(x, y, it) }
            for (i in 0 until channels) sum += abs(c[i] - raw[i])
        }
        return sum.toDouble() / (image.width * image.height * channels)
    }

    @Test fun colorPicture_encoded_readsBackCloseWithAnotherDecoder() {
        val image = jpeg(203, 157, 3, 95)
        assertEquals(203, image.width); assertEquals(157, image.height)
        assertTrue("${averageError(image, 3)}", averageError(image, 3) < 2.0)
    }

    @Test fun colorPictureWithHalvedColor_encoded_readsBackClose() {
        val e = averageError(jpeg(320, 240, 3, 85), 3)
        assertTrue("$e", e < 6.0)
    }

    @Test fun grayPicture_encoded_readsBackClose() {
        val e = averageError(jpeg(131, 77, 1, 90), 1)
        assertTrue("$e", e < 2.0)
    }

    private fun store(tone: Tone = Tone.PHOTO) = ScanStore(folder.root, 300, 95, tone)

    private fun scan(store: ScanStore, w: Int, asked: Int, got: Int, upsideDown: Boolean) {
        store.startPage(0, w, asked, 1)
        for (y in 0 until got) store.row(ByteArray(w) { x -> if (y < 16 && x < 16) 0 else -1 })
        store.endPage(got, upsideDown)
    }

    @Test fun shortSheet_stored_endsWhereThePaperEnded() {
        val s = store()
        scan(s, 100, 400, 250, false)
        assertEquals(250, ImageIO.read(s.pages.single().jpeg).height)
        assertFalse(folder.root.listFiles()!!.any { it.name.endsWith(".raw") })
    }

    @Test fun upsideDownPage_stored_isTurnedByHalf() {
        val s = store()
        scan(s, 100, 300, 300, true)
        val r = ImageIO.read(s.pages.single().jpeg).raster
        assertTrue(r.getSample(92, 292, 0) < 40)
        assertTrue(r.getSample(5, 5, 0) > 215)
    }

    @Test fun pages_writtenAsPdf_haveCorrectOffsetsAndSizes() {
        val s = store()
        scan(s, 2550, 100, 100, false)
        val p = s.pages.single()
        val out = ByteArrayOutputStream()
        PdfWriter.write(out, listOf(PdfPage(p.jpeg, p.width, p.height, 1, 300), PdfPage(p.jpeg, p.width, p.height, 1, 300, 1, Crop(0.0, 0.5, 1.0, 1.0))), "Tést")
        val text = String(out.toByteArray(), Charsets.ISO_8859_1)
        val start = text.substringAfterLast("startxref\n").substringBefore("\n").toInt()
        assertTrue(text.startsWith("xref", start))
        Regex("""(\d{10}) 00000 n""").findAll(text, start).forEachIndexed { i, m -> assertTrue(text.startsWith("${i + 1} 0 obj", m.groupValues[1].toInt())) }
        assertTrue(text.contains("/MediaBox [0.000 0.000 612.000 24.000] /Rotate 0"))
        assertTrue(text.contains("/MediaBox [0.000 0.000 612.000 12.000] /Rotate 90"))
    }

    @Test fun documentTone_applied_whitensPaperAndKeepsOrder() {
        val row = byteArrayOf(10, 120, -20) // 10, 120, 236
        Tone.DOCUMENT.apply(row)
        assertEquals(0, row[0].toInt()); assertEquals(-1, row[2].toInt()); assertTrue(row[1] in 100..127)
    }
}

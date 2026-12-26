package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.scan.PhotoOfPage
import org.junit.Assert.*
import org.junit.Test
import java.awt.Color
import java.awt.Polygon
import java.awt.image.BufferedImage

class PhotoOfPageTest {
    private fun photo(draw: (java.awt.Graphics2D) -> Unit): IntArray {
        val image = BufferedImage(160, 200, BufferedImage.TYPE_BYTE_GRAY)
        image.createGraphics().run { color = Color(70, 70, 70); fillRect(0, 0, 160, 200); draw(this) }
        return IntArray(160 * 200) { image.raster.getSample(it % 160, it / 160, 0) }
    }

    @Test fun tiltedPageWithPrint_searched_findsItsCorners() {
        val c = PhotoOfPage.findCorners(photo { g ->
            g.color = Color.WHITE; g.fill(Polygon(intArrayOf(30, 130, 140, 20), intArrayOf(20, 30, 180, 170), 4))
            g.color = Color.BLACK; for (y in 50..150 step 10) g.fillRect(45, y, 60, 3)
        }, 160, 200)!!
        assertEquals(30 / 160.0, c.topLeft.x, 0.03); assertEquals(20 / 200.0, c.topLeft.y, 0.03)
        assertEquals(140 / 160.0, c.bottomRight.x, 0.03); assertEquals(180 / 200.0, c.bottomRight.y, 0.03)
        assertEquals(130 / 160.0, c.topRight.x, 0.03); assertEquals(20 / 160.0, c.bottomLeft.x, 0.03)
    }

    @Test fun roundPlate_searched_isNotAPage() {
        assertNull(PhotoOfPage.findCorners(photo { g -> g.color = Color.WHITE; g.fillOval(20, 40, 120, 120) }, 160, 200))
    }

    @Test fun smallBrightSpot_searched_isNotAPage() {
        assertNull(PhotoOfPage.findCorners(photo { g -> g.color = Color.WHITE; g.fillRect(10, 10, 30, 30) }, 160, 200))
    }

    @Test fun pageInShadow_whitened_paperIsWhiteAndPrintStaysDark() {
        val w = 640; val h = 480
        val pixels = IntArray(w * h) { i ->
            val paper = 230 - (i % w) * 110 / w // a shadow from left to right
            val v = if (i % w % 40 < 4 && i / w % 30 < 15) paper / 6 else paper
            (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        PhotoOfPage.whiten(pixels, w, h)
        for (x in listOf(20, 300, 620)) assertTrue("$x", PhotoOfPage.luma(pixels[25 * w + x]) > 240)
        assertTrue(PhotoOfPage.luma(pixels[5 * w + 602]) < 90)
    }
}

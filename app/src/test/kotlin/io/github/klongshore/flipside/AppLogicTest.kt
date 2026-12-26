package io.github.klongshore.flipside

import android.print.PrintAttributes
import androidx.test.core.app.ApplicationProvider
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.core.output.Crop
import io.github.klongshore.flipside.data.*
import io.github.klongshore.flipside.print.Picture
import io.github.klongshore.flipside.service.FlipsidePrintService
import io.github.klongshore.flipside.ui.parseAddress
import io.github.klongshore.flipside.ui.shown
import io.github.klongshore.flipside.ui.stored
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AppLogicTest {
    private fun attributes(size: PrintAttributes.MediaSize, duplex: Int = PrintAttributes.DUPLEX_MODE_LONG_EDGE, color: Int = PrintAttributes.COLOR_MODE_COLOR) =
        PrintAttributes.Builder().setMediaSize(size).setDuplexMode(duplex).setColorMode(color).build()

    @Test fun letterTwoSidedFromPrintMenu_translated_printsTwoSidedOnPlainPaper() {
        val s = FlipsidePrintService.settingsFor(attributes(PrintAttributes.MediaSize.NA_LETTER), 2, AppSettings(), false) { null }
        assertEquals(Duplex.LONG_EDGE, s.duplex); assertEquals(PaperType.PLAIN, s.type); assertEquals(2, s.copies)
        assertEquals(Scaling.ACTUAL, s.scaling)
    }

    @Test fun smallPhotoTwoSidedFromPrintMenu_translated_becomesOneSidedPhoto() {
        val s = FlipsidePrintService.settingsFor(attributes(PrintAttributes.MediaSize.NA_INDEX_4X6), 1, AppSettings(photoType = PaperType.MATTE), false) { null }
        assertEquals(Duplex.OFF, s.duplex); assertEquals(PaperType.MATTE, s.type)
    }

    @Test fun ownOptionsFromPrintMenu_translated_win() {
        val options = mapOf("type" to "GLOSSY", "quality" to "HIGH", "borderless" to "true", "perSide" to "1", "flip" to "false")
        val s = FlipsidePrintService.settingsFor(attributes(PrintAttributes.MediaSize.NA_LETTER, PrintAttributes.DUPLEX_MODE_NONE, PrintAttributes.COLOR_MODE_MONOCHROME), 1, AppSettings(), true) { options[it] }
        assertEquals(PaperType.GLOSSY, s.type); assertEquals(Quality.HIGH, s.quality); assertTrue(s.borderless); assertFalse(s.color); assertEquals(Scaling.FILL, s.scaling)
    }

    @Test fun everyPaperSize_sentThroughAndroidsSizes_comesBackTheSame() {
        for (paper in PaperSize.entries) assertEquals(paper, FlipsidePrintService.paperFor(FlipsidePrintService.mediaSize(paper)))
        assertEquals(PaperSize.LETTER, FlipsidePrintService.paperFor(PrintAttributes.MediaSize.NA_LETTER.asLandscape()))
    }

    @Test fun settings_savedAndLoadedAgain_areTheSame() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val wanted = AppSettings(SavedPrinter("192.168.1.9", "MX", 631, "/ipp/print"), PrintSettings(PaperSize.A4, duplex = Duplex.SHORT_EDGE, color = false, quality = Quality.HIGH, guidedFlip = true),
            PaperType.LUSTER, 10, BackTurn.NEVER, false, false, true, false, true, true)
        Prefs(context).update { wanted }
        assertEquals(wanted, Prefs(context).now)
    }

    @Test fun addresses_parsed_acceptOnlySensibleOnes() {
        assertEquals("192.168.1.20", parseAddress(" 192.168.1.20 ")!!.host)
        assertEquals(631, parseAddress("printer.local")!!.port)
        parseAddress("10.0.2.2:6310+10000")!!.let { assertEquals(6310, it.port); assertEquals(10000, it.canonPortOffset) }
        for (bad in listOf("", "192.168.1", "192.168.1.300", "a b", "1.2.3.4:99999", "http://x/y")) assertNull(bad, parseAddress(bad))
    }

    @Test fun crop_turnedAndTurnedBack_isUnchanged() {
        val crop = Crop(0.1, 0.2, 0.7, 0.9)
        for (turns in 0..3) crop.shown(turns).stored(turns).let {
            assertEquals(crop.left, it.left, 1e-9); assertEquals(crop.top, it.top, 1e-9); assertEquals(crop.right, it.right, 1e-9); assertEquals(crop.bottom, it.bottom, 1e-9)
        }
        assertEquals("a quarter right puts the left edge on top", 0.1, crop.shown(1).top, 1e-9)
    }

    @Test fun croppedPictureTurnedRight_mapped_cornersLandInPlace() {
        val p = Picture(File("x"), 100, 200, turns = 1, crop = Crop(0.1, 0.1, 0.9, 0.6))
        assertEquals(100.0, p.size.width, 1e-9); assertEquals(80.0, p.size.height, 1e-9)
        val (x, y) = p.transform().map(10.0, 20.0) // top left of the crop goes to the top right
        assertEquals(100.0, x, 1e-9); assertEquals(0.0, y, 1e-9)
    }
}

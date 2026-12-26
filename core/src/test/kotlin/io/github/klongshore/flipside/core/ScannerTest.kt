package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.bjnp.BjnpClient
import io.github.klongshore.flipside.core.bjnp.BjnpDevice
import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.scan.*
import io.github.klongshore.flipside.core.status.StatusReader
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Runs the scanner code against tools/pretend_scanner.py, which SANE's own scanner software also accepts. */
class ScannerTest {
    @get:Rule val folder = TemporaryFolder()

    private inner class RawSink : ScanSink {
        inner class Page(val file: File, val width: Int, val asked: Int, val channels: Int, var rows: Int = 0, var upsideDown: Boolean = false)
        val pages = mutableListOf<Page>()
        private var out: OutputStream? = null
        override fun startPage(index: Int, width: Int, rows: Int, channels: Int) {
            assertEquals(pages.size, index)
            pages += Page(folder.newFile(), width, rows, channels)
            out = BufferedOutputStream(pages.last().file.outputStream())
        }
        override fun row(data: ByteArray) { out!!.write(data) }
        override fun endPage(rows: Int, upsideDown: Boolean) { out!!.close(); pages.last().rows = rows; pages.last().upsideDown = upsideDown }
    }

    private fun withScanner(vararg options: String, test: (Int) -> Unit) {
        val offset = nextOffset.getAndAdd(10)
        val report = File(folder.root, "report.json")
        PretendDevice("pretend_scanner.py", "--port-offset", "$offset", "--report", report.path, *options, folder = folder.root).use { test(offset) }
        assertTrue("the scanner had complaints: ${report.readText().take(2000)}", Regex(""""warnings": \[\s*]""").containsMatchIn(report.readText()))
    }

    private fun check(page: RawSink.Page, dpi: Int, side: Int, turned: Boolean, inches: Double = 11.0) {
        val (code, text) = PretendDevice.python(File(PretendDevice.tools, "check_scan.py").path, page.file.path, "$dpi", "${page.width}", "${page.rows}", "${page.channels}", "$side", if (turned) "1" else "0", "$inches")
        assertEquals(text, 0, code)
    }

    @Test fun glassAtEveryUsualResolution_scanned_everyPixelIsRight() = withScanner { offset ->
        for ((dpi, color) in listOf(75 to ScanColor.COLOR, 150 to ScanColor.GRAY, 300 to ScanColor.COLOR, 600 to ScanColor.GRAY)) {
            val sink = RawSink()
            assertEquals(1, PixmaScanner("127.0.0.1", offset).scan(ScanSettings(dpi = dpi, color = color), sink))
            check(sink.pages.single(), dpi, 1, false)
        }
    }

    @Test fun smallAreaAt2400Dpi_scanned_everyPixelIsRight() = withScanner { offset ->
        val sink = RawSink()
        PixmaScanner("127.0.0.1", offset).scan(ScanSettings(size = ScanSize.CARD, dpi = 2400, color = ScanColor.GRAY), sink)
        check(sink.pages.single(), 2400, 1, false)
    }

    @Test fun threeSheetsInFeeder_scannedOneSided_threeRightPages() = withScanner("--pages", "3") { offset ->
        val sink = RawSink()
        assertEquals(3, PixmaScanner("127.0.0.1", offset).scan(ScanSettings(ScanSource.FEEDER, dpi = 150), sink))
        sink.pages.forEachIndexed { i, p -> check(p, 150, i + 1, false) }
    }

    @Test fun twoSheetsInFeeder_scannedBothSides_backsAreMarkedUpsideDown() = withScanner("--pages", "2") { offset ->
        val sink = RawSink()
        assertEquals(4, PixmaScanner("127.0.0.1", offset).scan(ScanSettings(ScanSource.FEEDER_BOTH_SIDES, dpi = 150, color = ScanColor.GRAY), sink))
        assertEquals(listOf(false, true, false, true), sink.pages.map { it.upsideDown })
        sink.pages.forEachIndexed { i, p -> check(p, 150, i + 1, turned = i % 2 == 1) }
    }

    @Test fun lastPageNotAnnounced_scannedBothSides_stillEndsAfterAllSides() = withScanner("--pages", "2", "--last-flag", "0x28", "--joint-end") { offset ->
        val sink = RawSink()
        assertEquals(4, PixmaScanner("127.0.0.1", offset).scan(ScanSettings(ScanSource.FEEDER_BOTH_SIDES, dpi = 75), sink))
    }

    @Test fun oneConnectionForAllPages_scanned_works() = withScanner("--pages", "3") { offset ->
        assertEquals(3, PixmaScanner("127.0.0.1", offset, reconnectBetweenPages = false).scan(ScanSettings(ScanSource.FEEDER, dpi = 75), RawSink()))
    }

    @Test fun calendarBinding_scannedBothSides_backsStayAsTheyAre() = withScanner("--pages", "1") { offset ->
        val sink = RawSink()
        PixmaScanner("127.0.0.1", offset).scan(ScanSettings(ScanSource.FEEDER_BOTH_SIDES, dpi = 75, binding = Duplex.SHORT_EDGE), sink)
        assertEquals(listOf(false, false), sink.pages.map { it.upsideDown })
    }

    @Test fun answersInSmallPieces_scanned_everyPixelIsRight() = withScanner("--chunk", "1400", "--split-tcp", "7") { offset ->
        val sink = RawSink()
        PixmaScanner("127.0.0.1", offset).scan(ScanSettings(size = ScanSize.PHOTO_4X6, dpi = 75), sink)
        check(sink.pages.single(), 75, 1, false)
    }

    @Test fun pieceSizeDividesTheReply_scanned_doesNotHang() = withScanner("--block", "4080", "--chunk", "512", "--idle-every", "0") { offset ->
        val sink = RawSink()
        PixmaScanner("127.0.0.1", offset).scan(ScanSettings(size = ScanSize.CARD, dpi = 75), sink)
        check(sink.pages.single(), 75, 1, false)
    }

    @Test fun emptyFeeder_scanned_saysSoAndClosesTheJob() = withScanner("--pages", "0") { offset ->
        assertThrows(FeederEmpty::class.java) { PixmaScanner("127.0.0.1", offset, sleep = {}).scan(ScanSettings(ScanSource.FEEDER), RawSink()) }
    }

    @Test fun busyAtFirst_scanned_waitsAndSucceeds() = withScanner("--busy", "2") { offset ->
        assertEquals(1, PixmaScanner("127.0.0.1", offset).scan(ScanSettings(dpi = 75), RawSink()))
    }

    @Test fun stopPressedOnPrinter_scanned_reportsIt() = withScanner("--fail-at", "4") { offset ->
        assertThrows(ScanCancelled::class.java) { PixmaScanner("127.0.0.1", offset).scan(ScanSettings(), RawSink()) }
    }

    @Test fun cancelledHalfway_scannedAgain_secondScanIsRight() = withScanner("--block-delay", "60") { offset ->
        val scanner = PixmaScanner("127.0.0.1", offset)
        thread { Thread.sleep(2_500); scanner.cancel() }
        assertThrows(ScanCancelled::class.java) { scanner.scan(ScanSettings(), RawSink()) }
        val sink = RawSink()
        PixmaScanner("127.0.0.1", offset).scan(ScanSettings(dpi = 75), sink)
        check(sink.pages.single(), 75, 1, false)
    }

    @Test fun identityAndInk_asked_areRead() = withScanner { offset ->
        val client = BjnpClient("127.0.0.1", offset)
        assertTrue(client.identity(BjnpDevice.SCANNER)["MDL"]!!.contains("MX920"))
        assertEquals(listOf(70, 80, 40, 60, 50), StatusReader.read(client.statusText()).inks.map { it.percent })
    }

    @Test fun nobodyThere_asked_failsQuickly() {
        assertThrows(IOException::class.java) { BjnpClient("127.0.0.1", 30_000, timeoutMs = 100, tries = 2).statusText() }
    }

    private companion object { val nextOffset = AtomicInteger(20_000) }
}

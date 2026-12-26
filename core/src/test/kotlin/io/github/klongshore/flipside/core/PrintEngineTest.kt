package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.ipp.*
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.core.print.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.*
import java.awt.Color
import java.awt.Font
import java.awt.geom.AffineTransform
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.File
import java.io.IOException
import java.io.OutputStream
import javax.imageio.ImageIO
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class PrintEngineTest {
    @get:Rule val folder = TemporaryFolder()

    /** Draws big page numbers with a black corner at the top left, using Java's own graphics. */
    private val renderer = SideRenderer { plan, color ->
        object : SideRaster {
            override fun read(top: Int, rows: Int, into: ByteArray) {
                val image = BufferedImage(plan.width, rows, if (color) BufferedImage.TYPE_3BYTE_BGR else BufferedImage.TYPE_BYTE_GRAY)
                val g = image.createGraphics()
                g.color = Color.WHITE; g.fillRect(0, 0, plan.width, rows)
                g.translate(0, -top)
                for (cell in plan.cells) {
                    val h = g.create() as java.awt.Graphics2D
                    h.clip(Rectangle2D.Double(cell.clip.left, cell.clip.top, cell.clip.width, cell.clip.height))
                    cell.transform.run { h.transform(AffineTransform(a, b, c, d, tx, ty)) }
                    h.color = Color.BLACK; h.fillRect(20, 20, 60, 60)
                    h.color = Color.RED; h.font = Font(Font.SANS_SERIF, Font.BOLD, 200); h.drawString("${cell.source + 1}", 200, 450)
                }
                val data = (image.raster.dataBuffer as DataBufferByte).data
                if (!color) { data.copyInto(into); return }
                var i = 0
                while (i < data.size) { into[i] = data[i + 2]; into[i + 1] = data[i + 1]; into[i + 2] = data[i]; i += 3 }
            }
            override fun close() {}
        }
    }
    private val letter = SourceSize(612.0, 792.0, 72.0)

    private fun print(port: Int, pages: Int, s: PrintSettings, options: SendOptions = SendOptions(), first: Int = 0, progress: (PrintProgress) -> Unit = {}) {
        val sides = Placement.sides(List(pages) { letter }, s, 600)
        PrintEngine(IppClient(PrinterAddress("127.0.0.1", port)), options, sleep = { Thread.sleep(minOf(it, 100)) })
            .print("Test", sides, SheetPlanner.plan(sides.size, s.duplex != Duplex.OFF, s.copies), s, renderer, first, progress)
    }

    private fun withPrinter(vararg options: String, test: (Int, File) -> Unit) {
        val port = nextPort.getAndIncrement()
        val out = File(folder.root, "out$port").apply { mkdirs() }
        PretendDevice("pretend_printer.py", "--port", "$port", "--out", out.path, "--sheet-seconds", "0.1", *options, folder = folder.root).use { test(port, out) }
        val log = File(out, "log.json")
        if (log.exists()) Regex(""""problems": \[(.*?)]""", RegexOption.DOT_MATCHES_ALL).findAll(log.readText()).forEach { assertEquals("", it.groupValues[1].trim()) }
    }

    private fun corner(file: File, right: Boolean, bottom: Boolean): Boolean {
        val image = ImageIO.read(file)
        fun dark(x: Int, y: Int) = Color(image.getRGB(x, y)).run { red + green + blue } < 200
        // The black square sits at 20..80 points, which is about 28..111 pixels at 100 dpi.
        val x = if (right) image.width - 70 else 70
        val y = if (bottom) image.height - 70 else 70
        return dark(x, y)
    }

    @Test fun fivePages_printedTwoSided_threeSheetsUprightWithBlankLastBack() = withPrinter { port, out ->
        print(port, 5, PrintSettings(duplex = Duplex.LONG_EDGE), SendOptions(pagesPerJob = 0))
        val images = out.listFiles()!!.filter { it.extension == "png" }.map { it.name }.sorted()
        assertEquals(listOf(1, 2, 3).flatMap { listOf("job01-sheet$it-back.png", "job01-sheet$it-front.png") }, images)
        for (sheet in 1..2) for (side in listOf("front", "back")) assertTrue("$sheet $side", corner(File(out, "job01-sheet$sheet-$side.png"), false, false))
        assertTrue(File(out, "log.json").readText().contains("\"inked_rows\": 0"))
    }

    @Test fun shortEdge_printed_backIsNotTurned() = withPrinter { port, out ->
        print(port, 2, PrintSettings(duplex = Duplex.SHORT_EDGE))
        assertTrue(corner(File(out, "job01-sheet1-back.png"), false, false))
    }

    @Test fun turningSwitchedOff_printedLongEdge_backArrivesUnturned() = withPrinter("--raw") { port, out ->
        print(port, 2, PrintSettings(duplex = Duplex.LONG_EDGE), SendOptions(turnBacks = false))
        assertTrue(corner(File(out, "job01-sheet1-back.png"), false, false))
    }

    @Test fun sixPages_twoPerJob_threeJobsInOrder() = withPrinter { port, out ->
        val seen = mutableListOf<Int>()
        print(port, 6, PrintSettings(duplex = Duplex.LONG_EDGE), SendOptions(pagesPerJob = 2)) { seen += it.sheetsSent }
        assertEquals(3, Regex(""""job": """).findAll(File(out, "log.json").readText()).count())
        assertEquals(listOf(0, 1, 2, 3), seen.distinct())
    }

    @Test fun startingAtThirdSheet_printed_leavesOutTheFirstTwo() = withPrinter { port, out ->
        print(port, 6, PrintSettings(), SendOptions(pagesPerJob = 0), first = 2)
        assertEquals(4, out.listFiles()!!.count { it.extension == "png" })
    }

    @Test fun grayBorderlessPhoto_printed_followsThePrintersRules() = withPrinter { port, _ ->
        print(port, 1, PrintSettings(paper = PaperSize.PHOTO_4X6, type = PaperType.PLUS_GLOSSY_II, borderless = true, scaling = Scaling.FILL, color = false, quality = Quality.HIGH))
    }

    @Test fun busyPrinter_printed_waitsAndSucceeds() = withPrinter("--busy", "2") { port, out ->
        print(port, 1, PrintSettings())
        assertTrue(File(out, "job01-sheet1-front.png").exists())
    }

    @Test fun detailedPaperSettingsRefused_printed_triesPlainOnes() = withPrinter("--refuse-media-col") { port, out ->
        print(port, 1, PrintSettings(duplex = Duplex.LONG_EDGE))
        assertTrue(File(out, "log.json").readText().contains("na_letter_8.5x11in"))
    }

    @Test fun outOfPaper_printed_saysSoAndThenFinishes() = withPrinter("--paper-out-after", "1", "--paper-out-seconds", "2") { port, _ ->
        val problems = mutableSetOf<String>()
        print(port, 3, PrintSettings(), SendOptions(pagesPerJob = 0)) { problems += it.problems }
        assertEquals(setOf("media-empty-error"), problems)
    }

    @Test fun cancelledWhileSending_stopsWithoutError() = withPrinter { port, _ ->
        val s = PrintSettings()
        val engine = PrintEngine(IppClient(PrinterAddress("127.0.0.1", port)), SendOptions(pagesPerJob = 0))
        thread { Thread.sleep(1_500); engine.cancel() }
        assertThrows(PrintCancelled::class.java) {
            val sides = Placement.sides(List(60) { letter }, s, 600)
            engine.print("Test", sides, SheetPlanner.plan(60, false), s, renderer)
        }
    }

    @Test fun nobodyThere_printed_saysToCheckThePrinter() {
        val e = assertThrows(PrintStopped::class.java) { print(1, 1, PrintSettings()) }
        assertTrue(e.message!!.contains("didn't answer"))
        assertEquals(0, e.nextSheet)
    }

    // ---- without a printer ----

    private val info = PrinterInfo(listOf(
        IppAttribute("urf-supported", Tag.KEYWORD, "RS600", "DM3", "PQ4-5"), IppAttribute("printer-state", Tag.ENUM, 3),
    ).associateBy { it.name })

    private fun engineFor(client: IppClient) = PrintEngine(client, SendOptions(pagesPerJob = 2), sleep = {})

    @Test fun connectionLostInSecondJob_printed_saysWhereToGoOn() {
        val client = mock<IppClient> {
            on { printerInfo() } doReturn info
            on { print(any(), any()) } doReturn JobStatus(1, JobState.PROCESSING) doAnswer { throw IOException("gone") }
            on { job(any()) } doReturn JobStatus(1, JobState.COMPLETED)
        }
        val s = PrintSettings(duplex = Duplex.LONG_EDGE)
        val e = assertThrows(PrintStopped::class.java) {
            engineFor(client).print("x", Placement.sides(List(6) { letter }, s, 600), SheetPlanner.plan(6, true), s, renderer)
        }
        assertEquals(1, e.nextSheet)
        verify(client, times(2)).print(any(), any())
    }

    @Test fun answerLostAfterWholeJob_printed_isNotSentAgain() {
        val client = mock<IppClient> {
            on { printerInfo() } doReturn info
            on { print(any(), any()) } doAnswer { throw io.github.klongshore.flipside.core.net.AnswerLost(IOException("timeout")) }
        }
        engineFor(client).print("x", Placement.sides(listOf(letter), PrintSettings(), 100), SheetPlanner.plan(1, false), PrintSettings(), renderer)
        verify(client, times(1)).print(any(), any())
    }

    @Test fun printerWithoutJobReports_printed_endsOnceItIsIdle() {
        val client = mock<IppClient> {
            on { printerInfo() } doReturn info
            on { print(any(), any()) } doAnswer { call -> call.getArgument<(OutputStream) -> Unit>(1)(java.io.ByteArrayOutputStream()); JobStatus(0, JobState.UNKNOWN) }
        }
        engineFor(client).print("x", Placement.sides(listOf(letter), PrintSettings(), 100), SheetPlanner.plan(1, false), PrintSettings(), renderer)
        verify(client, never()).job(any())
    }

    @Test fun jobAborted_printed_isNotCalledDone() {
        val client = mock<IppClient> {
            on { printerInfo() } doReturn info
            on { print(any(), any()) } doReturn JobStatus(4, JobState.PROCESSING)
            on { job(4) } doReturn JobStatus(4, JobState.ABORTED)
        }
        assertThrows(PrintStopped::class.java) {
            engineFor(client).print("x", Placement.sides(listOf(letter), PrintSettings(), 100), SheetPlanner.plan(1, false), PrintSettings(), renderer)
        }
    }

    private companion object { val nextPort = AtomicInteger(26_310) }
}

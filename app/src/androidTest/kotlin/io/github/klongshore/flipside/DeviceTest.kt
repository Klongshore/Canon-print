package io.github.klongshore.flipside

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.data.AppSettings
import io.github.klongshore.flipside.data.SavedPrinter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Drives the app on an emulator against tools/pretend_printer.py and tools/pretend_scanner.py on
 * the computer it runs on. See the README for how to start them.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val app = context.flipside
    private val printer = SavedPrinter("10.0.2.2", "Canon MX920 series", 6310, "/ipp/print", 10_000)

    @Before fun start() {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        app.prefs.update { AppSettings(printer = printer, twoSidedTested = true) }
        app.status.reset(); app.status.refresh()
        rule.runOnUiThread { app.scanning.clear(); app.copying.clear() }
    }

    @After fun stop() { rule.runOnUiThread { app.printing.cancel(); app.printing.dismiss() } }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(400)
        device.takeScreenshot(File(context.getExternalFilesDir("shots"), "$name.png"))
    }

    private fun await(text: String, seconds: Int = 60) = rule.waitUntilAtLeastOneExists(hasText(text, substring = true), seconds * 1000L)
    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performClick()

    /** Delivers a share to the running screen, the way Android does when the app is already open. */
    private fun deliver(intent: Intent) = rule.runOnUiThread {
        val first = rule.activity.intent
        instrumentation.callActivityOnNewIntent(rule.activity, intent)
        rule.activity.intent = first // The test tools know the screen by the intent that opened it.
    }

    private fun send(action: String, type: String, files: List<File>) = deliver(
        Intent(action).setClass(context, MainActivity::class.java).setType(type).apply {
            if (files.size == 1) putExtra(Intent.EXTRA_STREAM, Uri.fromFile(files[0])) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { Uri.fromFile(it) }))
        })

    private fun pictures(count: Int) = List(count) { i ->
        val wide = i % 2 == 0
        val b = Bitmap.createBitmap(if (wide) 1600 else 1200, if (wide) 1200 else 1600, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.HSVToColor(floatArrayOf(i * 70f, 0.35f, 0.95f)))
        c.drawRect(40f, 40f, 240f, 240f, Paint().apply { color = Color.BLACK })
        c.drawText("Photo ${i + 1}", 300f, 700f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 220f })
        File(context.cacheDir, "photo${i + 1}.jpg").also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
    }

    private fun pdf(pages: Int) = File(context.cacheDir, "report.pdf").also { f ->
        val doc = PdfDocument()
        repeat(pages) { i ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, i + 1).create())
            page.canvas.drawRect(40f, 40f, 100f, 100f, Paint())
            page.canvas.drawText("Page ${i + 1}", 200f, 400f, Paint().apply { textSize = 60f })
            for (l in 0 until 20) page.canvas.drawText("A line of ordinary text, number $l, to see how small print comes out.", 100f, 440f + l * 14, Paint().apply { textSize = 11f })
            doc.finishPage(page)
        }
        f.outputStream().use { doc.writeTo(it) }
        doc.close()
    }

    /** Records whether this version of Android draws filled-in form fields; it isn't up to the app. */
    @Test fun filledForm_drawn_isRecorded() {
        val look = "0 0 0 rg 0 0 200 100 re f"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>", "<< /Type /Pages /Count 1 /Kids [3 0 R] >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Annots [4 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (name) /V (x) /F 4 /P 3 0 R /Rect [200 400 400 500] /AP << /N 5 0 R >> >>",
            "<< /Type /XObject /Subtype /Form /BBox [0 0 200 100] /Length ${look.length} >>\nstream\n$look\nendstream")
        val text = StringBuilder("%PDF-1.7\n")
        val at = objects.mapIndexed { i, o -> text.length.also { text.append("${i + 1} 0 obj\n$o\nendobj\n") } }
        val table = text.length
        text.append("xref\n0 6\n0000000000 65535 f \n"); at.forEach { text.append("%010d 00000 n \n".format(it)) }
        text.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n")
        val file = File(context.cacheDir, "form.pdf").apply { writeText(text.toString()) }
        val s = PrintSettings(scaling = Scaling.ACTUAL)
        val drawn = io.github.klongshore.flipside.print.PdfSource(file).use { io.github.klongshore.flipside.print.BitmapRenderer.preview(it, Placement.sides(it.sizes, s, 72)[0], true) }
        File(context.getExternalFilesDir("shots"), "form-fields.txt").writeText("drawn: ${Color.red(drawn.getPixel(300, 342)) < 128}")
    }

    @Test fun printMenuPage_drawnToTheEdge_isShrunkToFit() {
        fun page(margin: Float): File {
            val doc = PdfDocument(); val p = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
            p.canvas.drawRect(margin, margin, 612 - margin, 792 - margin, Paint().apply { color = Color.BLACK }); doc.finishPage(p)
            return File(context.cacheDir, "edge$margin.pdf").also { f -> f.outputStream().use { doc.writeTo(it) }; doc.close() }
        }
        val s = PrintSettings(scaling = Scaling.ACTUAL)
        fun left(margin: Float) = io.github.klongshore.flipside.print.PdfSource(page(margin)).use { pdf ->
            val source = io.github.klongshore.flipside.service.FlipsidePrintService.fitted(pdf, s)
            val drawn = io.github.klongshore.flipside.print.BitmapRenderer.preview(source, Placement.sides(source.sizes, s, 72)[0], true)
            (0 until drawn.width).first { Color.red(drawn.getPixel(it, 396)) < 128 }
        }
        assertEquals("a page with room keeps its size", 36.0, left(36f).toDouble(), 1.5)
        assertTrue("a page to the edge clears the margin", left(2f) in 17..30)
    }

    @Test fun testSheet_drawnForThePrinter_hasThreeEqualLinesOnEverySide() {
        for (paper in listOf(PaperSize.LETTER, PaperSize.A4)) {
            val file = io.github.klongshore.flipside.print.TestPages.twoSided(File(context.cacheDir, "sheet-$paper.pdf"), paper)
            val s = PrintSettings(paper = paper, duplex = Duplex.LONG_EDGE, scaling = Scaling.ACTUAL)
            val drawn = io.github.klongshore.flipside.print.PdfSource(file).use { io.github.klongshore.flipside.print.BitmapRenderer.preview(it, Placement.sides(it.sizes, s, 300)[0], true) }
            File(context.getExternalFilesDir("shots"), "sheet-$paper.png").outputStream().use { drawn.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val deep = 200 // 17 mm, just past the last line.
            val x = drawn.width / 8; val y = drawn.height * 9 / 10 // Clear of the words and the arrow.
            val sides = mapOf(
                "left" to List(deep) { drawn.getPixel(it, y) }, "right" to List(deep) { drawn.getPixel(drawn.width - 1 - it, y) },
                "top" to List(deep) { drawn.getPixel(x, it) }, "bottom" to List(deep) { drawn.getPixel(x, drawn.height - 1 - it) })
            for ((side, pixels) in sides) {
                val ink = mutableListOf<Int>(); var before = 0
                for (dark in pixels.map { 255 - Color.red(it) }) { if (dark > 0) { if (before == 0) ink += 0; ink[ink.size - 1] += dark }; before = dark }
                assertEquals("$paper $side lines, ink $ink", 3, ink.size)
                assertTrue("$paper $side ink $ink", ink.min() > ink.max() * 0.7)
            }
        }
    }

    @Test fun homeScreen_opened_showsThePrinterIsReady() {
        await("Ready"); shot("home")
    }

    @Test fun typedAddress_used_savesThePrinter() {
        app.prefs.update { AppSettings() }
        await("Find printer"); shot("home-first")
        tap("Find printer")
        rule.onNode(hasSetTextAction()).performTextInput("10.0.2.2:6310+10000")
        shot("find")
        rule.onNodeWithText("Use this address").performScrollTo().performClick()
        await("Try double-sided first")
        assert(app.prefs.now.printer?.host == "10.0.2.2")
    }

    @Test fun twoSidedTest_printed_finishesWithOneSheet() {
        app.prefs.update { it.copy(twoSidedTested = false) }
        await("Start the test"); tap("Start the test")
        await("lists double-sided"); shot("test")
        rule.onNodeWithText("Print the test sheet").performScrollTo().performClick()
        await("Done: 1 sheet"); shot("done")
    }

    @Test fun fivePhotos_sharedAndPrintedTwoSided_useThreeSheets() {
        send(Intent.ACTION_SEND_MULTIPLE, "image/*", pictures(5))
        await("3 sheets"); Thread.sleep(2_500); shot("print-photos")
        tap("Print")
        await("Done: 3 sheets", 180)
    }

    @Test fun fivePagePdf_openedAndPrintedTwoSided_usesThreeSheets() {
        send(Intent.ACTION_SEND, "application/pdf", listOf(pdf(5)))
        await("3 sheets"); Thread.sleep(2_500); shot("print-pdf")
        tap("Print")
        await("Sheet "); shot("printing")
        await("Done: 3 sheets", 180)
    }

    @Test fun borderlessPhoto_printedOnPhotoPaper_isOneSided() {
        app.prefs.update { it.copy(print = PrintSettings(paper = PaperSize.PHOTO_4X6, type = PaperType.PLUS_GLOSSY_II)) }
        send(Intent.ACTION_SEND, "image/*", pictures(1))
        await("1 sheet")
        rule.onNodeWithText("Borderless").performScrollTo().performClick()
        shot("print-borderless")
        tap("Print")
        await("Done: 1 sheet", 120)
    }

    @Test fun picture_openedInEditor_canBeTurned() {
        send(Intent.ACTION_SEND, "image/*", pictures(1))
        await("Crop, turn or reorder")
        rule.onNodeWithText("Crop, turn or reorder").performScrollTo().performClick()
        await("Picture 1 of 1"); Thread.sleep(1_500)
        rule.onNodeWithContentDescription("Turn right").performClick()
        Thread.sleep(1_500); shot("crop")
        tap("Done")
        await("1 sheet")
    }

    @Test fun guidedFlip_printed_asksForTheStackBetweenPasses() {
        app.prefs.update { it.copy(print = PrintSettings(duplex = Duplex.LONG_EDGE, guidedFlip = true)) }
        send(Intent.ACTION_SEND, "application/pdf", listOf(pdf(5)))
        await("3 sheets"); tap("Print")
        await("The fronts are done", 120); shot("flip")
        tap("Print the backs")
        await("Done: 3 sheets", 120)
    }

    @Test fun glassScan_run_givesAPage() {
        tapTile("Scan")
        shot("scan")
        rule.onAllNodes(hasText("Scan") and hasClickAction()).onLast().performClick()
        await("Scan more", 120); await("1 page"); Thread.sleep(1_500); shot("pages")
        tap("Save"); shot("save")
    }

    @Test fun feederScanBothSides_run_givesFourPagesReadyToPrint() {
        tapTile("Scan")
        rule.onNodeWithText("Glass").performClick()
        rule.onNodeWithText("Feeder, both sides").performClick()
        rule.onAllNodes(hasText("Scan") and hasClickAction()).onLast().performClick()
        Thread.sleep(3_000); shot("scanning")
        await("4 pages", 180); Thread.sleep(2_000); shot("pages-feeder")
        tap("Print")
        await("2 sheets"); Thread.sleep(2_000); shot("print-scan")
    }

    @Test fun copyFromGlass_made_printsOneSheet() {
        tapTile("Copy"); shot("copy")
        rule.onAllNodes(hasText("Copy in color") and hasClickAction()).onLast().performClick()
        await("Done: 1 sheet", 180)
    }

    @Test fun statusScreen_opened_showsInkLevels() {
        tapTile("Ink and status")
        await("70%"); shot("status")
    }

    @Test fun otherScreens_opened_show() {
        tapTile("Care and help"); shot("help")
        rule.onNodeWithContentDescription("Back").performClick()
        tapTile("Camera page"); shot("camera")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Settings").performClick(); shot("settings")
    }

    /** Goes through Android's own print screen, the way Chrome or Gmail would. */
    @Test fun webPage_printedFromAndroidsPrintMenu_isDoneAndTheNextPrintIsTwoSided() {
        deliver(Intent(Intent.ACTION_SEND).setClass(context, MainActivity::class.java).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "http://10.0.2.2:6310/page"))
        rule.waitUntil(60_000) { rule.onAllNodes(hasText("Print") and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        shot("web"); tap("Print")
        val spooler = "com.android.printspooler"
        assumeTrue("this emulator has no print screen", device.wait(Until.hasObject(By.pkg(spooler)), 30_000))
        Thread.sleep(3_000)
        device.takeScreenshot(File(context.getExternalFilesDir("shots"), "menu-1.png"))
        if (!device.hasObject(By.text("MX920 with Flipside"))) {
            device.findObject(By.res(spooler, "destination_spinner"))?.click(); Thread.sleep(1_500)
            if (!device.hasObject(By.text("MX920 with Flipside"))) { device.findObject(By.textStartsWith("All printers"))?.click(); Thread.sleep(3_000) }
            device.takeScreenshot(File(context.getExternalFilesDir("shots"), "menu-2.png"))
            device.wait(Until.findObject(By.textContains("MX920 with Flipside")), 10_000).click()
        }
        Thread.sleep(3_000)
        (device.findObject(By.res(spooler, "expand_collapse_handle")) ?: device.findObject(By.res(spooler, "summary_content")))?.click()
        Thread.sleep(1_500)
        device.takeScreenshot(File(context.getExternalFilesDir("shots"), "menu-3.png"))
        device.findObject(By.res(spooler, "print_button")).click()
        // Android asks once whether to trust a print service that didn't come with the device.
        device.wait(Until.findObject(By.res("android", "button1")), 5_000)?.let {
            device.takeScreenshot(File(context.getExternalFilesDir("shots"), "menu-4.png")); it.click()
        }
        val end = System.currentTimeMillis() + 120_000
        while (app.printing.state.value !is io.github.klongshore.flipside.print.PrintState.Finished) {
            check(System.currentTimeMillis() < end) { "still ${app.printing.state.value}" }
            Thread.sleep(200)
        }

        // The next print from an app that says nothing about sides: two-sided is chosen already.
        rule.runOnUiThread { app.printing.dismiss() }
        rule.activityRule.scenario.onActivity { a ->
            a.getSystemService(android.print.PrintManager::class.java).print("Second", object : android.print.PrintDocumentAdapter() {
                override fun onLayout(old: android.print.PrintAttributes?, new: android.print.PrintAttributes, signal: android.os.CancellationSignal?, done: LayoutResultCallback, extras: android.os.Bundle?) =
                    done.onLayoutFinished(android.print.PrintDocumentInfo.Builder("Second").setPageCount(2).build(), true)
                override fun onWrite(pages: Array<out android.print.PageRange>, to: android.os.ParcelFileDescriptor, signal: android.os.CancellationSignal?, done: WriteResultCallback) {
                    val pdf = pdf(2); java.io.FileOutputStream(to.fileDescriptor).use { out -> pdf.inputStream().use { it.copyTo(out) } }
                    done.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                }
            }, null)
        }
        if (device.wait(Until.hasObject(By.res(spooler, "print_button")), 20_000)) {
            Thread.sleep(3_000)
            (device.findObject(By.res(spooler, "expand_collapse_handle")) ?: device.findObject(By.res(spooler, "summary_content")))?.click()
            Thread.sleep(1_500)
            device.takeScreenshot(File(context.getExternalFilesDir("shots"), "menu-5.png"))
        }
        device.findObject(By.res(spooler, "print_button")).click()
        val end2 = System.currentTimeMillis() + 120_000
        while (app.printing.state.value !is io.github.klongshore.flipside.print.PrintState.Finished) {
            check(System.currentTimeMillis() < end2) { "still ${app.printing.state.value}" }
            Thread.sleep(200)
        }
        assertEquals("two pages on one sheet", 1, (app.printing.state.value as io.github.klongshore.flipside.print.PrintState.Finished).sheets)
    }

    private fun tapTile(title: String) { await(title); rule.onNode(hasText(title) and hasClickAction()).performScrollTo().performClick(); rule.waitForIdle() }
}

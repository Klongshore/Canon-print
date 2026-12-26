package io.github.klongshore.flipside.service

import android.print.PrintAttributes
import android.print.PrintAttributes.MediaSize
import android.print.PrintAttributes.Resolution
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.layout.PaperSize
import io.github.klongshore.flipside.core.layout.PaperType
import io.github.klongshore.flipside.core.layout.PrintSettings
import io.github.klongshore.flipside.core.layout.Quality
import io.github.klongshore.flipside.core.layout.Scaling
import io.github.klongshore.flipside.data.AppSettings
import io.github.klongshore.flipside.data.PrinterStatus
import io.github.klongshore.flipside.data.SavedPrinter
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.Imports
import io.github.klongshore.flipside.print.PageSource
import io.github.klongshore.flipside.print.PdfSource
import io.github.klongshore.flipside.print.PrintRequest
import io.github.klongshore.flipside.print.PrintState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException

/** Puts the printer in Android's own print menu, with the two-sided choice switched on. */
class FlipsidePrintService : PrintService() {
    private val requests = HashMap<android.print.PrintJobId, PrintRequest>()

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession = Session()

    private inner class Session : PrinterDiscoverySession() {
        private var tracking: Job? = null

        override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
            val s = flipside.prefs.now
            s.printer?.let { addPrinters(listOf(describe(it, s, PrinterInfo.STATUS_IDLE))) }
        }
        override fun onStopPrinterDiscovery() {}
        override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {}

        override fun onStartPrinterStateTracking(printerId: PrinterId) {
            val s = flipside.prefs.now
            val printer = s.printer?.takeIf { it.host == printerId.localId } ?: return
            addPrinters(listOf(describe(printer, s, PrinterInfo.STATUS_IDLE)))
            tracking = flipside.scope.launch {
                val online = PrinterStatus.ask(printer).online
                // The choices stay even when it's asleep, since a print job can wake it.
                if (!isDestroyed) addPrinters(listOf(describe(printer, s, if (online) PrinterInfo.STATUS_IDLE else PrinterInfo.STATUS_UNAVAILABLE)))
            }
        }
        override fun onStopPrinterStateTracking(printerId: PrinterId) { tracking?.cancel() }
        override fun onDestroy() { tracking?.cancel() }
    }

    private fun describe(printer: SavedPrinter, settings: AppSettings, status: Int): PrinterInfo {
        val id = generatePrinterId(printer.host)
        return PrinterInfo.Builder(id, "MX920 with Flipside", status)
            .setDescription(printer.name)
            .setCapabilities(capabilities(id, settings))
            .build()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val app = flipside
        val info = printJob.info
        val name = printJob.document.info.name.ifBlank { "Document" }
        val data = printJob.document.data
        if (data == null || !printJob.start()) { printJob.fail("The document didn't arrive."); return }
        app.scope.launch {
            val file = Imports.newFile(this@FlipsidePrintService, ".pdf")
            try {
                withContext(Dispatchers.IO) { data.use { d -> FileInputStream(d.fileDescriptor).use { from -> file.outputStream().use { from.copyTo(it) } } } }
            } catch (_: IOException) {
                printJob.fail("The document didn't arrive."); return@launch
            }
            val wanted = settingsFor(info.attributes, info.copies, app.prefs.now, info.hasAdvancedOption(OPTION_TYPE)) { info.getAdvancedStringOption(it) }
            val request = PrintRequest(name, wanted, onState = { follow(printJob, it) }) {
                PdfSource(file).let { pdf -> fitted(pdf, wanted) }
            }
            // It may have been cancelled while the document was on its way.
            if (printJob.isCancelled) return@launch
            requests[printJob.id] = request
            app.printing.start(request)
        }
    }

    private fun follow(job: PrintJob, state: PrintState) {
        WorkService.attention(this, state)
        when (state) {
            is PrintState.Working -> {
                if (job.isBlocked) job.start()
                val p = state.progress
                if (p.sheetsTotal > 0) job.setProgress(p.sheetsSent.toFloat() / p.sheetsTotal)
            }
            is PrintState.TurnStack -> job.block("Fronts are done. Open Flipside Print to print the backs.")
            is PrintState.Stopped -> job.block(state.message)
            is PrintState.Finished -> { job.complete(); requests.remove(job.id) }
            PrintState.Idle -> { if (!job.isCompleted) job.cancel(); requests.remove(job.id) }
        }
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        val request = requests.remove(printJob.id)
        if (request != null) flipside.printing.cancel(request)
        printJob.cancel()
    }

    companion object {
        const val OPTION_TYPE = "type"
        const val OPTION_QUALITY = "quality"
        const val OPTION_BORDERLESS = "borderless"
        const val OPTION_PER_SIDE = "perSide"
        const val OPTION_FLIP = "flip"

        // In points: 6.4 mm at the sides, 5 mm at the top and bottom.
        private const val SIDE_MARGIN = 18.1
        private const val END_MARGIN = 14.2

        /** Android measures paper in thousandths of an inch. */
        fun mediaSize(paper: PaperSize): MediaSize = when (paper) {
            PaperSize.LETTER -> MediaSize.NA_LETTER
            PaperSize.LEGAL -> MediaSize.NA_LEGAL
            PaperSize.A4 -> MediaSize.ISO_A4
            PaperSize.A5 -> MediaSize.ISO_A5
            PaperSize.B5 -> MediaSize.JIS_B5
            PaperSize.PHOTO_4X6 -> MediaSize.NA_INDEX_4X6
            else -> MediaSize("flipside_${paper.name}", paper.label, paper.width * 1000 / 2540, paper.height * 1000 / 2540)
        }

        fun paperFor(size: MediaSize?): PaperSize = PaperSize.entries.firstOrNull { mediaSize(it).id == size?.id }
            ?: size?.let { PaperSize.closestTo(it.widthMils * 254 / 100, it.heightMils * 254 / 100) } ?: PaperSize.LETTER

        fun duplexMode(duplex: Duplex) = when (duplex) {
            Duplex.OFF -> PrintAttributes.DUPLEX_MODE_NONE
            Duplex.LONG_EDGE -> PrintAttributes.DUPLEX_MODE_LONG_EDGE
            Duplex.SHORT_EDGE -> PrintAttributes.DUPLEX_MODE_SHORT_EDGE
        }

        fun capabilities(id: PrinterId, settings: AppSettings): PrinterCapabilitiesInfo {
            val b = PrinterCapabilitiesInfo.Builder(id)
            for (paper in PaperSize.entries) b.addMediaSize(mediaSize(paper), paper == settings.print.paper)
            b.addResolution(Resolution("600", "600 dpi", 600, 600), true)
            b.setColorModes(PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME,
                if (settings.print.color) PrintAttributes.COLOR_MODE_COLOR else PrintAttributes.COLOR_MODE_MONOCHROME)
            b.setDuplexModes(PrintAttributes.DUPLEX_MODE_NONE or PrintAttributes.DUPLEX_MODE_LONG_EDGE or PrintAttributes.DUPLEX_MODE_SHORT_EDGE, duplexMode(settings.print.duplex))
            // The printer does need margins, but some versions of Android's web view make them eight times
            // too wide. So apps may use the whole sheet, and fitted() makes room for the margins.
            b.setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            return b.build()
        }

        /** Combines Android's print choices with this app's own page of options. */
        fun settingsFor(a: PrintAttributes, copies: Int, app: AppSettings, hasOptions: Boolean, option: (String) -> String?): PrintSettings {
            val paper = paperFor(a.mediaSize)
            val usual = when {
                paper.isEnvelope -> PaperType.ENVELOPE
                paper in app.print.type.sizes -> app.print.type
                paper in app.photoType.sizes -> app.photoType
                else -> PaperType.entries.first { paper in it.sizes }
            }
            val type = if (hasOptions) PaperType.entries.firstOrNull { it.name == option(OPTION_TYPE) } ?: usual else usual
            val borderless = hasOptions && option(OPTION_BORDERLESS) == "true"
            val perSide = if (hasOptions) option(OPTION_PER_SIDE)?.toIntOrNull() ?: 1 else 1
            return PrintSettings(
                paper = paper, type = type,
                duplex = when (a.duplexMode) {
                    PrintAttributes.DUPLEX_MODE_LONG_EDGE -> Duplex.LONG_EDGE
                    PrintAttributes.DUPLEX_MODE_SHORT_EDGE -> Duplex.SHORT_EDGE
                    else -> Duplex.OFF
                },
                color = a.colorMode != PrintAttributes.COLOR_MODE_MONOCHROME,
                quality = Quality.entries.firstOrNull { hasOptions && it.name == option(OPTION_QUALITY) } ?: app.print.quality,
                copies = copies.coerceAtLeast(1),
                borderless = borderless,
                scaling = if (borderless) Scaling.FILL else if (perSide > 1) Scaling.FIT else Scaling.ACTUAL,
                pagesPerSide = perSide,
                guidedFlip = if (hasOptions && option(OPTION_FLIP) != null) option(OPTION_FLIP) == "true" else app.print.guidedFlip,
            ).checked().first
        }

        /** Pages keep their size unless they aren't this paper's size or reach into the margins the printer needs. */
        fun fitted(pdf: PdfSource, s: PrintSettings): PageSource {
            val sheet = s.paper
            val exact = pdf.sizes.all { PaperSize.closestTo((it.width * 2540 / 72).toInt(), (it.height * 2540 / 72).toInt()) == sheet }
            val room = exact && (s.borderless || !pdf.reachesEdge(SIDE_MARGIN, END_MARGIN))
            if (room || s.scaling != Scaling.ACTUAL) return pdf
            // Without a real size, "actual size" means fit to the printable area.
            return object : PageSource by pdf { override val sizes = pdf.sizes.map { it.copy(unitsPerInch = 0.0) } }
        }
    }
}

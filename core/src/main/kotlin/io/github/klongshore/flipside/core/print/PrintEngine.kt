package io.github.klongshore.flipside.core.print

import io.github.klongshore.flipside.core.ipp.IppClient
import io.github.klongshore.flipside.core.ipp.IppException
import io.github.klongshore.flipside.core.ipp.JobState
import io.github.klongshore.flipside.core.ipp.JobTicket
import io.github.klongshore.flipside.core.ipp.PrinterInfo
import io.github.klongshore.flipside.core.ipp.PrinterState
import io.github.klongshore.flipside.core.layout.Cassette
import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.layout.PrintSettings
import io.github.klongshore.flipside.core.layout.Sheet
import io.github.klongshore.flipside.core.layout.SheetPlanner
import io.github.klongshore.flipside.core.layout.SidePlan
import io.github.klongshore.flipside.core.raster.UrfWriter
import io.github.klongshore.flipside.core.net.AnswerLost
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream

/** Draws one side in horizontal strips, so that a whole 600 dpi sheet never sits in memory. */
interface SideRaster : Closeable {
    /** Fills [into] with [rows] rows from row [top]: three bytes a pixel in colour, one in gray. */
    fun read(top: Int, rows: Int, into: ByteArray)
}

fun interface SideRenderer {
    fun open(plan: SidePlan, color: Boolean): SideRaster
}

/** Choices about how jobs are sent, as opposed to how they should look. */
data class SendOptions(
    /** Pages in one job before the next one starts; 0 sends everything together. */
    val pagesPerJob: Int = 2,
    /** Overrides what the printer says about turning the back of a sheet. */
    val turnBacks: Boolean? = null,
    val chooseCassette: Boolean = true,
)

data class PrintProgress(
    val sheetsSent: Int,
    val sheetsTotal: Int,
    /** Part of the current job that has been sent, from 0 to 1. */
    val sending: Float = 0f,
    val waiting: Boolean = false,
    /** What the printer reports is in the way, as its own keywords. */
    val problems: List<String> = emptyList(),
)

class PrintCancelled : IOException("Cancelled")

/** Printing stopped. Everything before sheet [nextSheet] (from 0) had been finished. */
class PrintStopped(val nextSheet: Int, message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Prints planned sheets: draws them, sends them a few pages at a time and waits for each job to
 * finish before the next. Runs on the caller's thread; [cancel] may come from any other.
 */
class PrintEngine(
    private val client: IppClient,
    private val options: SendOptions = SendOptions(),
    /** The resolution the sides were laid out for. */
    private val dpi: Int = 600,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        client.stopSending()
    }

    fun print(
        name: String,
        sides: List<SidePlan>,
        sheets: List<Sheet>,
        settings: PrintSettings,
        renderer: SideRenderer,
        firstSheet: Int = 0,
        progress: (PrintProgress) -> Unit = {},
    ) {
        val info = greet(firstSheet)
        if (!info.takesUrf && info.formats.isNotEmpty()) {
            throw PrintStopped(firstSheet, "This printer doesn't list the page format this app sends.")
        }
        val duplex = settings.duplex != Duplex.OFF
        val turn = duplex && (options.turnBacks ?: PrinterInfo.turnsBack(info.sheetBack, settings.duplex))
        var done = firstSheet
        for (batch in SheetPlanner.batches(sheets.drop(firstSheet), duplex, options.pagesPerJob)) {
            progress(PrintProgress(done, sheets.size))
            try {
                val watch = Watch { problems -> progress(PrintProgress(done, sheets.size, problems = problems)) }
                watch.use {
                    sendBatch(name, sides, batch, settings, info, renderer, turn) { part ->
                        watch.moved()
                        progress(PrintProgress(done, sheets.size, part))
                    }
                }.let { id -> waitFor(id) { problems -> progress(PrintProgress(done, sheets.size, 1f, true, problems)) } }
            } catch (e: PrintCancelled) {
                throw e
            } catch (e: PrintStopped) {
                throw PrintStopped(done, e.message.orEmpty(), e.cause)
            } catch (e: IOException) {
                if (cancelled) throw PrintCancelled()
                throw PrintStopped(done, if (e is IppException) e.message.orEmpty() else "The connection to the printer was lost.", e)
            }
            done += batch.size
            progress(PrintProgress(done, sheets.size))
        }
    }

    /** The first question can go unanswered while the printer wakes up. */
    private fun greet(firstSheet: Int): PrinterInfo {
        var problem: IOException? = null
        repeat(3) {
            checkCancelled()
            try { return client.printerInfo() } catch (e: IOException) { problem = e }
            pause(2_000)
        }
        checkCancelled()
        throw PrintStopped(firstSheet, "The printer didn't answer. Check that it's on and on the same Wi-Fi.", problem)
    }

    private fun sendBatch(
        name: String, sides: List<SidePlan>, batch: List<Sheet>, settings: PrintSettings,
        info: PrinterInfo, renderer: SideRenderer, turn: Boolean, sent: (Float) -> Unit,
    ): Int {
        var plain = false
        var tries = 0
        while (true) {
            checkCancelled()
            val ticket = JobTicket.of(name, "image/urf", settings, info, options.chooseCassette, plain)
            try {
                val job = client.print(ticket) { out -> writeDocument(out, sides, batch, settings, info, renderer, turn, sent) }
                return job.id
            } catch (_: AnswerLost) {
                // The printer has the whole job, so sending it again would print it twice. Watch the printer instead.
                return 0
            } catch (e: IppException) {
                // A refused job was never created, so sending it again can't print it twice.
                when {
                    e.isBusy && tries < BUSY_TRIES -> { tries++; pause(5_000) }
                    e.isBadAttribute && !plain -> plain = true
                    else -> throw e
                }
            }
        }
    }

    private fun writeDocument(
        out: OutputStream, sides: List<SidePlan>, batch: List<Sheet>, settings: PrintSettings,
        info: PrinterInfo, renderer: SideRenderer, turn: Boolean, sent: (Float) -> Unit,
    ) {
        val duplex = settings.duplex != Duplex.OFF
        val pages: List<SidePlan> = batch.flatMap { sheet ->
            val blank = sides[0].copy(cells = emptyList())
            val front = sheet.front?.let { sides[it] } ?: blank
            if (!duplex) listOf(front) else {
                val back = sheet.back?.let { sides[it] } ?: blank
                listOf(front, if (turn) back.turned() else back)
            }
        }
        val quality = if (settings.quality.ipp in info.qualities) settings.quality.ipp else 4
        val writer = UrfWriter(out, pages.size)
        pages.forEachIndexed { index, plan ->
            val page = writer.startPage(
                plan.width, plan.height, dpi, settings.color, settings.duplex, quality,
                settings.type.urfCode, if (options.chooseCassette) info.inputSlot(settings.cassette == Cassette.UPPER) else 0,
            )
            val strip = ByteArray(plan.width * (if (settings.color) 3 else 1) * STRIP_ROWS)
            if (plan.cells.isEmpty()) strip.fill(-1)
            val raster = if (plan.cells.isEmpty()) null else renderer.open(plan, settings.color)
            raster.use {
                var top = 0
                while (top < plan.height) {
                    checkCancelled()
                    val rows = minOf(STRIP_ROWS, plan.height - top)
                    raster?.read(top, rows, strip)
                    page.writeRows(strip, rows)
                    top += rows
                    sent((index + top.toFloat() / plan.height) / pages.size)
                }
            }
            page.finish()
        }
    }

    /** Waits until the job is over, telling [problems] about anything the printer needs meanwhile. */
    private fun waitFor(id: Int, problems: (List<String>) -> Unit) {
        var silent = 0
        var idle = 0
        while (true) {
            if (cancelled) {
                if (id > 0) try { client.cancel(id) } catch (_: IOException) {}
                throw PrintCancelled()
            }
            try {
                val job = if (id > 0) try { client.job(id) } catch (e: IppException) {
                    if (e.isNotFound) return // Forgotten by the printer, so it's finished with it.
                    null
                } else null
                when (job?.state) {
                    JobState.COMPLETED -> return
                    JobState.CANCELED -> throw PrintStopped(0, "The job was cancelled at the printer.")
                    JobState.ABORTED -> throw PrintStopped(0, "The printer gave up on the job.")
                    else -> Unit
                }
                val info = client.printerInfo()
                silent = 0
                problems((info.reasons + job?.reasons.orEmpty().filter { "stopped" in it }).distinct())
                // Some printers never report on jobs. Three quiet looks in a row mean this one is done.
                idle = if (info.state == PrinterState.IDLE && info.reasons.none { it.endsWith("-error") }) idle + 1 else 0
                if (idle >= (if (job == null || job.state == JobState.UNKNOWN) 3 else 15)) return
            } catch (e: PrintStopped) {
                throw e
            } catch (e: IOException) {
                // An old printer can stop answering while it prints.
                if (++silent > SILENT_TRIES) throw e
            }
            pause(2_000)
        }
    }

    /**
     * Looks at the printer whenever a job stops moving, since a printer without paper simply stops
     * reading. Breaks the job off when the printer has been gone for a few minutes.
     */
    private inner class Watch(private val problems: (List<String>) -> Unit) : Closeable {
        @Volatile private var last = System.nanoTime()
        @Volatile private var over = false
        private val thread = Thread {
            var gone = 0
            while (!over) {
                try { Thread.sleep(2_000) } catch (_: InterruptedException) { return@Thread }
                if ((System.nanoTime() - last) / 1_000_000_000 < 10) { gone = 0; continue }
                try {
                    val reasons = client.printerInfo().reasons
                    gone = 0
                    if (!over) problems(reasons)
                } catch (_: IOException) {
                    // One missed answer means little; an old printer can be too busy to give one.
                    if (++gone >= GONE_TRIES && !over) client.stopSending()
                }
            }
        }.apply { isDaemon = true; start() }

        fun moved() { last = System.nanoTime() }
        override fun close() { over = true; thread.interrupt() }
    }

    private fun pause(ms: Long) {
        var left = ms
        while (left > 0 && !cancelled) { val step = minOf(left, 250); sleep(step); left -= step }
    }

    private fun checkCancelled() { if (cancelled) throw PrintCancelled() }

    private companion object {
        const val STRIP_ROWS = 256
        const val BUSY_TRIES = 60
        const val SILENT_TRIES = 90
        const val GONE_TRIES = 40
    }
}

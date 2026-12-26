package io.github.klongshore.flipside.print

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import io.github.klongshore.flipside.core.ipp.IppClient
import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.layout.GuidedFlip
import io.github.klongshore.flipside.core.layout.Placement
import io.github.klongshore.flipside.core.layout.PrintSettings
import io.github.klongshore.flipside.core.layout.Quality
import io.github.klongshore.flipside.core.layout.Sheet
import io.github.klongshore.flipside.core.layout.SheetPlanner
import io.github.klongshore.flipside.core.layout.SidePlan
import io.github.klongshore.flipside.core.print.PrintCancelled
import io.github.klongshore.flipside.core.print.PrintEngine
import io.github.klongshore.flipside.core.print.PrintProgress
import io.github.klongshore.flipside.core.print.PrintStopped
import io.github.klongshore.flipside.data.Prefs
import io.github.klongshore.flipside.service.WorkService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class Pass { ONLY, FRONTS, BACKS }

sealed interface PrintState {
    data object Idle : PrintState
    data class Working(val title: String, val pass: Pass, val progress: PrintProgress, val printerTurns: Boolean = false) : PrintState
    /** The fronts are done, and the stack has to go back into the cassette. */
    data class TurnStack(val title: String, val sheets: Int) : PrintState
    data class Stopped(val title: String, val message: String, val done: Int, val total: Int, val pass: Pass) : PrintState
    data class Finished(val title: String, val sheets: Int) : PrintState

    val isBusy get() = this is Working || this is TurnStack || this is Stopped
}

class PrintRequest(
    val title: String,
    val settings: PrintSettings,
    /** Set by the test sheets, which try one way of turning backs whatever Settings says. */
    val turnBacks: Boolean? = null,
    val onState: (PrintState) -> Unit = {},
    val open: () -> PageSource,
)

/** Runs one print at a time, for the app's own screens and for Android's print menu alike. */
class PrintRunner(private val context: Context, private val prefs: Prefs, private val scope: CoroutineScope) {
    private val current = MutableStateFlow<PrintState>(PrintState.Idle)
    val state = current.asStateFlow()

    private val turn = Mutex()
    private var running: PrintRequest? = null
    private var engine: PrintEngine? = null
    private var answer: CompletableDeferred<Boolean>? = null
    private val cancelled = HashSet<PrintRequest>()

    fun start(request: PrintRequest) {
        scope.launch {
            turn.withLock {
                if (cancelled.remove(request)) return@withLock
                running = request
                WorkService.start(context)
                try { run(request) } finally { running = null; engine = null; answer = null; cancelled.remove(request) }
            }
        }
    }

    /** Stops [request], or whatever is printing now. */
    fun cancel(request: PrintRequest? = running) {
        request ?: return
        cancelled += request
        if (request === running) {
            engine?.let { e -> scope.launch(Dispatchers.IO) { e.cancel() } }
            answer?.complete(false)
        }
    }

    /** Goes on after a stop, or with the backs once the stack is loaded. */
    fun goOn() { answer?.complete(true) }

    /** Puts a finished print out of sight. */
    fun dismiss() { if (!current.value.isBusy) current.value = PrintState.Idle }

    private fun show(request: PrintRequest, state: PrintState) { current.value = state; request.onState(state) }

    private suspend fun ask(): Boolean {
        val question = CompletableDeferred<Boolean>()
        answer = question
        return question.await().also { answer = null }
    }

    private suspend fun run(request: PrintRequest) {
        val title = request.title
        show(request, PrintState.Working(title, Pass.ONLY, PrintProgress(0, 0)))
        var source: PageSource? = null
        try {
            val settings = request.settings.checked().first
            val opened = withContext(Dispatchers.IO) { request.open() }
            source = opened
            val sides = Placement.sides(opened.sizes, settings, DPI)
            if (sides.isEmpty()) throw IllegalStateException("There are no pages to print.")
            val twoSided = settings.duplex != Duplex.OFF
            val sheets = SheetPlanner.plan(sides.size, twoSided, settings.copies)
            if (twoSided && settings.guidedFlip) {
                val single = settings.copy(duplex = Duplex.OFF)
                pass(request, Pass.FRONTS, opened, sides, GuidedFlip.fronts(sheets, prefs.now.flipLastFirst), single)
                show(request, PrintState.TurnStack(title, sheets.size))
                if (!ask()) throw PrintCancelled()
                val backs = if (GuidedFlip.turnsBack(settings.duplex, prefs.now.flipOpposite)) sides.map { it.turned() } else sides
                pass(request, Pass.BACKS, opened, backs, GuidedFlip.backs(sheets), single)
            } else {
                pass(request, Pass.ONLY, opened, sides, sheets, settings)
            }
            show(request, PrintState.Finished(title, sheets.size))
        } catch (_: PrintCancelled) {
            show(request, PrintState.Idle)
        } catch (e: CancellationException) {
            show(request, PrintState.Idle)
            throw e
        } catch (e: Exception) {
            // Nothing has reached the printer yet: the file couldn't be opened or drawn.
            show(request, PrintState.Stopped(title, openingProblem(e), 0, 0, Pass.ONLY))
            ask()
            show(request, PrintState.Idle)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { source?.close() } }
        }
    }

    private fun openingProblem(e: Exception) = when (e) {
        is SecurityException -> "This PDF is protected with a password. Open it in the app that has the password and print from there."
        is IllegalStateException -> e.message ?: "This file can't be printed."
        else -> "This file can't be opened for printing."
    }

    private suspend fun pass(request: PrintRequest, pass: Pass, source: PageSource, sides: List<SidePlan>, sheets: List<Sheet>, settings: PrintSettings) {
        var next = 0
        while (true) {
            if (request in cancelled) throw PrintCancelled()
            val printer = prefs.now.printer
            val locks = Locks(context)
            var at = next
            try {
                if (printer == null) throw PrintStopped(next, "Choose your printer first.")
                val options = prefs.now.send.let { if (request.turnBacks != null) it.copy(turnBacks = request.turnBacks) else it }
                val e = PrintEngine(IppClient(printer.address), options, DPI)
                engine = e
                val renderer = BitmapRenderer(source, halfDetail = source.isPictures && settings.quality != Quality.HIGH)
                withContext(Dispatchers.IO) {
                    e.print(request.title, sides, sheets, settings, renderer, next) { p ->
                        at = p.sheetsSent
                        scope.launch { if (engine === e) show(request, PrintState.Working(request.title, pass, p, settings.duplex != Duplex.OFF)) }
                    }
                }
                engine = null
                return
            } catch (stop: PrintStopped) {
                engine = null
                locks.release()
                next = stop.nextSheet
                show(request, PrintState.Stopped(request.title, stop.message.orEmpty(), next, sheets.size, pass))
                if (!ask()) throw PrintCancelled()
            } catch (_: OutOfMemoryError) {
                engine = null
                locks.release()
                next = at
                show(request, PrintState.Stopped(request.title, "This page is too large for this device's memory. Close other apps and go on, or print it at Standard quality.", next, sheets.size, pass))
                if (!ask()) throw PrintCancelled()
            } finally {
                locks.release()
            }
        }
    }

    /** Keeps the processor and Wi-Fi awake while pages are on their way. */
    private class Locks(context: Context) {
        private val cpu = context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flipside:print")
        @Suppress("DEPRECATION")
        private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "flipside:print")
        init { runCatching { cpu?.acquire(2 * 60 * 60 * 1000L) }; runCatching { wifi?.acquire() } }
        fun release() { runCatching { if (cpu?.isHeld == true) cpu.release() }; runCatching { if (wifi?.isHeld == true) wifi.release() } }
    }

    private companion object { const val DPI = 600 }
}

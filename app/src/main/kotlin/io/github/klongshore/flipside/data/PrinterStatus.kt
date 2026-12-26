package io.github.klongshore.flipside.data

import io.github.klongshore.flipside.core.bjnp.BjnpClient
import io.github.klongshore.flipside.core.bjnp.BjnpDevice
import io.github.klongshore.flipside.core.ipp.IppClient
import io.github.klongshore.flipside.core.ipp.PrinterInfo
import io.github.klongshore.flipside.core.status.DeviceStatus
import io.github.klongshore.flipside.core.status.InkLevel
import io.github.klongshore.flipside.core.status.StatusReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The latest answers from the printer. Printing and Canon's own status come over separate routes. */
data class StatusReport(
    val checking: Boolean = false,
    val checked: Boolean = false,
    val info: PrinterInfo? = null,
    val infoError: String? = null,
    val device: DeviceStatus? = null,
    val deviceError: String? = null,
    val scanner: Map<String, String>? = null,
) {
    val online get() = info != null || device != null
    val inks: List<InkLevel> get() = device?.inks?.ifEmpty { null } ?: info?.let { StatusReader.fromMarkers(it.markers) }.orEmpty()

    fun asText(printer: SavedPrinter?): String = buildString {
        appendLine("Flipside Print printer check")
        appendLine("Address: ${printer?.host}:${printer?.port}${printer?.path}")
        appendLine("\n[Printing, IPP]")
        appendLine(info?.asText() ?: "No answer: $infoError")
        appendLine("\n[Status, BJNP]")
        appendLine(device?.raw?.trimEnd('\u0000') ?: "No answer: $deviceError")
        appendLine("\n[Scanner, BJNP]")
        appendLine(scanner?.entries?.joinToString("\n") { "${it.key} = ${it.value}" } ?: "No answer")
    }
}

class PrinterStatus(private val prefs: Prefs, private val scope: CoroutineScope) {
    private val state = MutableStateFlow(StatusReport())
    val report = state.asStateFlow()
    private var job: Job? = null

    fun refresh() {
        val printer = prefs.now.printer ?: return
        if (job?.isActive == true) return
        state.value = state.value.copy(checking = true)
        job = scope.launch { state.value = ask(printer) }
    }

    /** Forgets what another printer said. */
    fun reset() { job?.cancel(); job = null; state.value = StatusReport() }

    companion object {
        /**
         * Finds the path the printer takes jobs at. Discovery names it, but a typed address doesn't,
         * and older printers use other paths than today's standard one.
         */
        suspend fun locate(printer: SavedPrinter): Pair<SavedPrinter, StatusReport> {
            val first = ask(printer)
            if (first.info != null || !first.online) return printer to first
            for (path in listOf("/ipp/print", "/ipp/printer", "/ipp", "/").filter { it != printer.path }) {
                val other = printer.copy(path = path)
                val info = withContext(Dispatchers.IO) { runCatching { IppClient(other.address).printerInfo() }.getOrNull() } ?: continue
                return other to first.copy(info = info, infoError = null)
            }
            return printer to first
        }

        suspend fun ask(printer: SavedPrinter): StatusReport = withContext(Dispatchers.IO) {
            coroutineScope {
                val info = async { runCatching { IppClient(printer.address).printerInfo() } }
                val device = async { runCatching { StatusReader.read(BjnpClient(printer.host, printer.canonPortOffset).statusText()) } }
                val scanner = async { runCatching { BjnpClient(printer.host, printer.canonPortOffset).identity(BjnpDevice.SCANNER) } }
                StatusReport(
                    checking = false, checked = true,
                    info = info.await().getOrNull(), infoError = info.await().exceptionOrNull()?.message,
                    device = device.await().getOrNull(), deviceError = device.await().exceptionOrNull()?.message,
                    scanner = scanner.await().getOrNull(),
                )
            }
        }
    }
}

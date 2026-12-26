package io.github.klongshore.flipside.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.core.output.Tone
import io.github.klongshore.flipside.core.scan.*
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.PictureSource
import io.github.klongshore.flipside.print.PrintRequest
import io.github.klongshore.flipside.scan.ScanState

private const val FIT = 0
private const val CUSTOM = -1

/** Copies by scanning and then printing, so it can do anything the print screen can. */
@Composable
fun CopyScreen(back: () -> Unit, go: (String) -> Unit) {
    val app = LocalContext.current.flipside
    val runner = app.copying
    val state by runner.state.collectAsStateWithLifecycle()
    val pages by runner.pages.collectAsStateWithLifecycle()
    val saved by app.prefs.settings.collectAsStateWithLifecycle()
    var print by remember { mutableStateOf(app.prefs.now.print.copy(duplex = Duplex.OFF)) }
    var notes by remember { mutableStateOf(emptyList<String>()) }
    var source by rememberSaveable { mutableStateOf(ScanSource.GLASS) }
    var original by rememberSaveable { mutableStateOf(ScanSize.LETTER) }
    var density by rememberSaveable { mutableIntStateOf(0) }
    var size by rememberSaveable { mutableIntStateOf(FIT) }
    var percent by rememberSaveable { mutableIntStateOf(100) }
    val scan = ScanSettings(source, original, if (print.quality == Quality.HIGH) 600 else 300, if (print.color) ScanColor.COLOR else ScanColor.GRAY).checked()
    // One page off the glass onto one side needs no questions in between.
    val single = source == ScanSource.GLASS && print.duplex == Duplex.OFF && print.pagesPerSide == 1

    fun change(edit: (PrintSettings) -> PrintSettings) { edit(print).checked().let { (s, n) -> print = s; notes = n } }
    fun start() = runner.scan(scan, if (print.type.isPhoto) Tone.levels(maxOf(0, density * 10), 255) else Tone.copyDensity(density), 92)
    fun printCopies() {
        val pictures = runner.release().map { it.picture }
        val settings = print.copy(scaling = if (size == FIT) Scaling.FIT else Scaling.ACTUAL, scalePercent = when (size) { FIT -> 100; CUSTOM -> percent; else -> size })
        app.printing.start(PrintRequest(if (pictures.size == 1) "Copy" else "Copy of ${pictures.size} pages", settings) { PictureSource(pictures) })
        go(Route.PROGRESS)
    }

    LaunchedEffect(state) {
        if (state is ScanState.Finished && (single || source.isFeeder)) printCopies()
    }

    Page("Copy", back, bottom = {
        BottomAction {
            val s = state
            when {
                s is ScanState.Scanning -> {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (s.stopping) "Stopping" else "Scanning page ${s.page + 1}")
                        LinearProgressIndicator({ s.part }, Modifier.fillMaxWidth())
                    }
                    OutlinedButton({ runner.cancel() }, enabled = !s.stopping) { Text("Stop") }
                }
                saved.printer == null -> Button({ go(Route.FIND) }) { Text("Choose printer") }
                pages.isNotEmpty() -> {
                    TextButton({ runner.clear() }) { Text("Start over") }
                    if (source == ScanSource.GLASS) OutlinedButton(::start) { Text("Scan page ${pages.size + 1}") }
                    Button(::printCopies) { Text(if (pages.size == 1) "Print 1 page" else "Print ${pages.size} pages") }
                }
                else -> Button(::start) { Text(if (print.color) "Copy in color" else "Copy in black") }
            }
        }
    }) {
        (state as? ScanState.Failed)?.let { Panel(attention = true) { Text(it.message); TextButton({ runner.acknowledge() }) { Text("OK") } } }
        if (pages.isNotEmpty() && state !is ScanState.Scanning) Panel(attention = true) {
            Text(if (pages.size == 1) "Page 1 is scanned." else "${pages.size} pages are scanned.")
            Text("Put the next page on the glass and scan it, or print what you have.")
        }
        notes.forEach { Panel(attention = true) { Text(it) } }
        SectionTitle("Original")
        Choice("From", ScanSource.entries, scan.source, { it.label }) { source = it }
        Choice("Original size", ScanSize.entries.filter { it.fits(scan.source) }, scan.size, { it.label }) { original = it }
        SectionTitle("Copy")
        Stepper("Copies", print.copies, 1..99) { v -> change { it.copy(copies = v) } }
        DuplexChoice(print) { v -> change { it.copy(duplex = v) } }
        Choice("Size", listOf(FIT, 100, 70, 86, 94, 115, 141, 156, 183, CUSTOM), size, {
            when (it) {
                FIT -> "Fit to page"; 100 -> "Same size"; 70 -> "70%, A4 to A5"; 86 -> "86%, A4 to B5"; 94 -> "94%, A4 to Letter"; 115 -> "115%, B5 to A4"
                141 -> "141%, A5 to A4"; 156 -> "156%, 5 x 7 to Letter"; 183 -> "183%, 4 x 6 to Letter"; else -> "Other"
            }
        }) { size = it }
        if (size == CUSTOM) Column {
            Stepper("Percent", percent, 25..400, name = { "$it%" }) { percent = it }
            Slider(percent.toFloat(), { percent = it.toInt() }, valueRange = 25f..400f)
        }
        Stepper("Darkness", density, -4..4, name = { if (it > 0) "+$it" else "$it" }) { density = it }
        Choice("Per side", listOf(1, 2, 4), print.pagesPerSide, { if (it == 1) "1 page" else "$it pages" }) { v -> change { it.copy(pagesPerSide = v) } }
        PaperChoices(print, ::change)
        ColorAndQuality(print, ::change)
    }
}

package io.github.klongshore.flipside.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.ipp.PrinterInfo
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.data.BackTurn
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.*

/** Walks through the two-page test and sets the app up to match what came out. */
@Composable
fun TestScreen(back: () -> Unit, go: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.flipside
    val status by app.status.report.collectAsStateWithLifecycle()
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    val printing by app.printing.state.collectAsStateWithLifecycle()
    var printed by rememberSaveable { mutableStateOf(false) }
    // One answer to a sheet; the next needs a new sheet, or a second tap would undo the first.
    var answered by rememberSaveable { mutableStateOf(false) }
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { app.status.refresh() }

    fun print(flip: Boolean) {
        val s = PrintSettings(duplex = Duplex.LONG_EDGE, scaling = Scaling.ACTUAL, guidedFlip = flip, paper = if (settings.print.paper == PaperSize.A4) PaperSize.A4 else PaperSize.LETTER)
        app.printing.start(PrintRequest("Double-sided test", s) { PdfSource(TestPages.twoSided(Imports.newFile(context, ".pdf"), s.paper)) })
        printed = true; answered = false; result = null
        go(Route.PROGRESS)
    }

    Page("Double-sided test", back) {
        SectionTitle("1. Printer check")
        val info = status.info
        when {
            settings.printer == null -> { Note("Choose your printer first."); Button({ go(Route.FIND) }) { Text("Find printer") } }
            status.checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
            info == null -> { Panel(attention = true) { Text("The printer isn't answering. Check that it's on and on the same Wi-Fi.") }; TextButton({ app.status.refresh() }) { Text("Check again") } }
            else -> Text(if (info.saysDuplex) "Your printer answers, and it lists double-sided printing over Wi-Fi." else "Your printer answers but doesn't list double-sided printing over Wi-Fi. Try the test anyway.")
        }
        SectionTitle("2. Print the test sheet")
        Text("Load a few sheets of plain ${if (settings.print.paper == PaperSize.A4) "A4" else "Letter"} paper in the lower cassette. The test uses one sheet and prints on both sides.")
        Button({ print(false) }, enabled = settings.printer != null && !printing.isBusy) { Text(if (printed) "Print it again" else "Print the test sheet") }

        SectionTitle("3. Look at the sheet")
        Text("Hold the side with the big 1 upright. Turn the sheet over from right to left, like a page in a book.")
        Note("The white border outside the outer line is normal. The printer can't reach it on a two-sided sheet.")
        val now = settings.backTurn.value ?: PrinterInfo.turnsBack(info?.sheetBack ?: io.github.klongshore.flipside.core.ipp.SheetBack.ROTATED, Duplex.LONG_EDGE)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                app.prefs.update { it.copy(twoSidedTested = true, print = it.print.copy(duplex = Duplex.LONG_EDGE, guidedFlip = false)) }
                answered = true
                result = "Double-sided works. It's now the usual choice for documents and photos on plain paper."
            }, Modifier.fillMaxWidth(), enabled = !answered) { Text("The 2 is on the back and upright") }
            OutlinedButton({
                app.prefs.update { it.copy(backTurn = if (now) BackTurn.NEVER else BackTurn.ALWAYS) }
                answered = true
                result = "The app now ${if (now) "leaves the backs as they are" else "turns the backs"}. Print the sheet again to be sure."
            }, Modifier.fillMaxWidth(), enabled = !answered) { Text("The 2 is on the back but upside down") }
            OutlinedButton({
                app.prefs.update { it.copy(print = it.print.copy(duplex = Duplex.LONG_EDGE, guidedFlip = true)) }
                answered = true
                result = "The printer ignored the request, so the app now uses guided flip: it prints the fronts, asks you to load the stack again, and prints the backs. Try it with the button below."
            }, Modifier.fillMaxWidth(), enabled = !answered) { Text("The 2 is on a second sheet") }
        }
        result?.let { Panel(attention = true) { Text(it) } }
        if (settings.print.guidedFlip) {
            Button({ print(true) }, enabled = !printing.isBusy) { Text("Test guided flip") }
            Note("If both sides look right after guided flip, you're done.")
            TextButton({ app.prefs.update { it.copy(twoSidedTested = true) }; back() }) { Text("Finish the test") }
        }
        SectionTitle("If nothing prints")
        Note("Look at the printer's screen for a message first. Then try Settings, Let the printer choose the cassette. Ink and status has a printer check you can copy and pass on.")
    }
}

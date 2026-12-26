package io.github.klongshore.flipside.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.data.BackTurn
import io.github.klongshore.flipside.flipside

@Composable
fun SettingsScreen(back: () -> Unit, go: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.flipside
    val s by app.prefs.settings.collectAsStateWithLifecycle()

    Page("Settings", back) {
        SectionTitle("Printer")
        LinkRow(Icons.Default.Print, s.printer?.name ?: "No printer yet", s.printer?.host ?: "Tap to find it") { go(Route.FIND) }
        LinkRow(Icons.Default.Flip, "Double-sided test", if (s.twoSidedTested) "Done. Run it again any time" else "Not done yet") { go(Route.TEST) }
        LinkRow(Icons.Default.Menu, "Android's print menu", "Check that Flipside Print is on") { runCatching { context.startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) } }

        SectionTitle("Usual choices")
        Note("The print screen starts with these. It also remembers what you used last.")
        fun change(edit: (io.github.klongshore.flipside.core.layout.PrintSettings) -> io.github.klongshore.flipside.core.layout.PrintSettings) = app.prefs.update { it.copy(print = edit(it.print).checked().first) }
        DuplexChoice(s.print) { v -> change { it.copy(duplex = v) } }
        PaperChoices(s.print, ::change)
        ColorAndQuality(s.print, ::change)

        SectionTitle("Double-sided")
        Toggle("Guided flip", s.print.guidedFlip, note = "Prints the fronts, then you load the stack again for the backs. Use it if the printer won't turn paper over for this app") { on -> change { it.copy(guidedFlip = on) } }
        Choice("Backs", BackTurn.entries, s.backTurn, { it.label }, note = "Change this if backs come out upside down") { v -> app.prefs.update { it.copy(backTurn = v) } }
        Toggle("Guided flip: turn the backs around", s.flipOpposite, note = "If backs come out upside down after guided flip") { on -> app.prefs.update { it.copy(flipOpposite = on) } }
        Toggle("Guided flip: print fronts from the last page", s.flipLastFirst, note = "Turn this off if backs land on the wrong sheets") { on -> app.prefs.update { it.copy(flipLastFirst = on) } }

        SectionTitle("If a print or scan fails")
        Choice("Pages in one job", listOf(2, 4, 10, 20, 0), s.pagesPerJob, { if (it == 0) "All together" else "$it" }, note = "MX920 owners report that long jobs stop partway. Two at a time is the safest and slowest") { v -> app.prefs.update { it.copy(pagesPerJob = v) } }
        Toggle("Let the printer choose the cassette", !s.chooseCassette, note = "The app normally asks for the lower cassette for plain paper and the upper one for small photo paper") { on -> app.prefs.update { it.copy(chooseCassette = !on) } }
        Toggle("New connection for each scanned page", s.reconnectBetweenPages, note = "Try the other way if the feeder stops after one page") { on -> app.prefs.update { it.copy(reconnectBetweenPages = on) } }

        SectionTitle("About")
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        Note("Flipside Print $version. Made for one person's MX920. It has no ads, accounts or tracking, and pages go straight to the printer over your own network. It isn't made or supported by Canon.")
    }
}

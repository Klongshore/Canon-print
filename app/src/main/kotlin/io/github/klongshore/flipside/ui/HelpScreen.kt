package io.github.klongshore.flipside.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.core.status.SupportCodes
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.*

private class Guide(val title: String, val note: String?, vararg val steps: String)

private val care = listOf(
    Guide("Nozzle check", "Prints a pattern that shows blocked nozzles. Uses 1 sheet.", "Load plain Letter or A4 paper in the lower cassette and open the output tray.", "Press Menu and choose Setup, then Maintenance.", "Choose Print nozzle check pattern and press OK.", "Gaps in the grid or white stripes mean the head needs cleaning."),
    Guide("Clean the print head", "Takes about 2 minutes and uses some ink.", "Press Menu and choose Setup, then Maintenance.", "Choose Cleaning and press OK.", "Print the nozzle check afterwards when the printer offers it."),
    Guide("Deep cleaning", "Only after two normal cleanings didn't help. It uses more ink, and Canon says to wait 24 hours before doing it again.", "Press Menu and choose Setup, then Maintenance.", "Choose Deep cleaning and press OK."),
    Guide("Line up the print head", "For crooked lines or blurry color. Needs 1 sheet of Letter or A4 Matte Photo Paper.", "Press Menu and choose Setup, then Maintenance.", "Choose Auto head alignment and press OK. It takes about 4 minutes."),
)
private val network = listOf(
    Guide("Connect the printer to Wi-Fi", "The printer has to do this itself, on its own screen. It only uses 2.4 GHz Wi-Fi.", "Press Menu and choose Setup, Device settings, then LAN settings.", "Choose Wireless LAN setup.", "Press the WPS button on your router if it has one. Or choose Standard setup, pick your network and type its password."),
    Guide("Find the printer's address", null, "Press Menu and choose Setup, Device settings, then LAN settings.", "Choose Confirm LAN settings, then WLAN setting list.", "Look for the IPv4 address."),
    Guide("The app can't find the printer", null, "Check that this device and the printer are on the same Wi-Fi, and not on a guest network.", "On the printer, go to LAN settings, Other settings, Bonjour settings, and check that it's enabled.", "Type the printer's address by hand under Find your printer.", "In your router, give the printer a fixed address so it doesn't change."),
    Guide("Update the printer's software", null, "Press Menu and choose Setup, Device settings, then Firmware update."),
    Guide("Quiet mode and power saving", null, "Press Menu and choose Setup.", "Quiet setting makes it slower and quieter, always or at set hours.", "ECO settings has two-sided copying from the printer's own buttons."),
)

@Composable
fun HelpScreen(back: () -> Unit) {
    val context = LocalContext.current
    val app = context.flipside
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    val printing by app.printing.state.collectAsStateWithLifecycle()
    var code by rememberSaveable { mutableStateOf("") }

    Page("Care and help", back) {
        SectionTitle("Print quality")
        Panel {
            Text("Color and line check", style = MaterialTheme.typography.titleMedium)
            Note("A page this app draws, with every color and thin lines. It shows most problems without going to the printer's menu.")
            Button({
                val paper = if (settings.print.paper == PaperSize.A4) PaperSize.A4 else PaperSize.LETTER
                app.printing.start(PrintRequest("Color and line check", PrintSettings(paper = paper, quality = Quality.HIGH)) { PdfSource(TestPages.colors(Imports.newFile(context, ".pdf"))) })
            }, enabled = settings.printer != null && !printing.isBusy) { Text("Print it") }
        }
        Note("The next steps run from the printer's own screen.")
        care.forEach { GuideCard(it) }
        SectionTitle("Wi-Fi and settings")
        network.forEach { GuideCard(it) }
        LinkRow(Icons.Default.Wifi, "This device's Wi-Fi settings") { runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } }
        settings.printer?.let { p -> LinkRow(Icons.Default.Language, "Open the printer's own page", "Some MX920 printers show one at ${p.host}") { openLink(context, "http://${p.host}/") } }

        SectionTitle("Error codes")
        OutlinedTextField(code, { code = it.take(4).uppercase() }, singleLine = true, label = { Text("Code on the printer's screen") }, modifier = Modifier.fillMaxWidth())
        if (code.length == 4) {
            val known = SupportCodes.find(code)
            Panel(attention = known != null) {
                if (known != null) { Text(known.meaning, style = MaterialTheme.typography.titleMedium); Text(known.fix) } else Text("This app doesn't have that code.")
                TextButton({ openLink(context, SupportCodes.manualPage(code)) }) { Text("Open Canon's page for $code") }
            }
        }
        SectionTitle("From Canon")
        LinkRow(Icons.AutoMirrored.Filled.MenuBook, "MX920 manual") { openLink(context, "https://ij.manual.canon/ij/webmanual/Manual/M/MX920%20series/EN/CNT/Top.html") }
        LinkRow(Icons.Default.Download, "MX922 support page", "Drivers, manuals and supplies") { openLink(context, "https://www.usa.canon.com/support/p/pixma-mx922") }
        LinkRow(Icons.Default.Palette, "Creative Park", "Paper crafts, cards and calendars to print") { openLink(context, "https://creativepark.canon/en/index.html") }
    }
}

@Composable
private fun GuideCard(g: Guide) {
    var open by rememberSaveable(g.title) { mutableStateOf(false) }
    Panel {
        LinkRow(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, g.title, g.note) { open = !open }
        if (open) g.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", Modifier.padding(start = 8.dp)) }
    }
}

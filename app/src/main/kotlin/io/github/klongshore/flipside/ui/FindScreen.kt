package io.github.klongshore.flipside.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.github.klongshore.flipside.data.PrinterFinder
import io.github.klongshore.flipside.data.PrinterStatus
import io.github.klongshore.flipside.data.SavedPrinter
import io.github.klongshore.flipside.flipside
import kotlinx.coroutines.launch

@Composable
fun FindScreen(back: () -> Unit) {
    val context = LocalContext.current
    val app = context.flipside
    val scope = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycleScope
    val found = remember { mutableStateListOf<SavedPrinter>() }
    var typed by rememberSaveable { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        PrinterFinder(context).find().collect { p ->
            val at = found.indexOfFirst { it.host == p.host }
            // The AirPrint answer knows the exact path, so it wins over Canon's own.
            if (at < 0) found += p else if (found[at].name.startsWith("Canon printer") || p.path != "/ipp/print") found[at] = p
        }
    }

    fun choose(p: SavedPrinter) {
        app.prefs.update { it.copy(printer = p, twoSidedTested = it.twoSidedTested && it.printer?.host == p.host) }
        app.status.reset(); app.status.refresh()
        back()
    }

    fun tryAddress() {
        val printer = parseAddress(typed)
        if (printer == null) { problem = "Type the address the way the printer shows it, like 192.168.1.20."; return }
        checking = true; problem = null
        scope.launch {
            val (located, report) = PrinterStatus.locate(printer)
            checking = false
            if (report.online || report.scanner != null) choose(located.copy(name = report.info?.name?.ifBlank { null } ?: "Canon MX920"))
            else problem = "Nothing answered at ${printer.host}. Check the address and that the printer is on."
        }
    }

    Page("Find your printer", back) {
        Note("The printer has to be on and on the same Wi-Fi as this device. The MX920 only uses 2.4 GHz Wi-Fi, which most routers share with 5 GHz.")
        for (p in found) Panel {
            LinkRow(Icons.Default.Print, p.name, p.host) { if (!checking) { checking = true; scope.launch { val (located, _) = PrinterStatus.locate(p); checking = false; choose(located) } } }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Note(if (checking) "Checking the printer" else if (found.isEmpty()) "Looking for printers" else "Still looking")
        }
        SectionTitle("Or type its address")
        Note("On the printer, press Menu, then choose Setup, Device settings, LAN settings, Confirm LAN settings, WLAN setting list. Look for the IPv4 address.")
        OutlinedTextField(
            typed, { typed = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Address") }, singleLine = true, isError = problem != null,
            supportingText = problem?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false), keyboardActions = KeyboardActions { tryAddress() },
        )
        Button({ tryAddress() }, enabled = !checking && typed.isNotBlank()) { Text(if (checking) "Checking" else "Use this address") }
    }
}

/**
 * Reads "192.168.1.20" or a host name. For testing against a pretend printer it also takes a port,
 * and a number after "+" that shifts Canon's own ports: "10.0.2.2:6310+10000".
 */
fun parseAddress(text: String): SavedPrinter? {
    val m = Regex("""([A-Za-z0-9.\-]+)(?::(\d{1,5}))?(?:\+(\d{1,5}))?""").matchEntire(text.trim().removePrefix("http://").removeSuffix("/")) ?: return null
    val (host, port, offset) = m.destructured
    if (host.all { it.isDigit() || it == '.' } && !Regex("""(\d{1,3}\.){3}\d{1,3}""").matches(host)) return null
    if (host.split('.').any { it.isEmpty() || (it.toIntOrNull() ?: 0) > 255 && host.all { c -> c.isDigit() || c == '.' } }) return null
    if (port.isNotEmpty() && port.toInt() !in 1..65535) return null
    return SavedPrinter(host, host, port.toIntOrNull() ?: 631, canonPortOffset = offset.toIntOrNull() ?: 0)
}

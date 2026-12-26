package io.github.klongshore.flipside.ui

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.status.*
import io.github.klongshore.flipside.flipside

fun openLink(context: Context, address: String) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) } catch (_: ActivityNotFoundException) {}
}

@Composable
fun StatusScreen(back: () -> Unit, go: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.flipside
    val status by app.status.report.collectAsStateWithLifecycle()
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    var details by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { app.status.refresh(); onPauseOrDispose {} }

    Page("Ink and status", back, actions = { IconButton({ app.status.refresh() }, enabled = !status.checking) { Icon(Icons.Default.Refresh, "Check again") } }) {
        val printer = settings.printer
        if (printer == null) { Note("Choose your printer first."); Button({ go(Route.FIND) }) { Text("Find printer") }; return@Page }
        if (status.checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        Panel(attention = status.checked && (!status.online || status.info?.reasons?.isNotEmpty() == true || status.device?.codes?.isNotEmpty() == true)) {
            Text(printer.name, style = MaterialTheme.typography.titleMedium)
            when {
                !status.checked -> Text("Checking")
                !status.online -> Text("The printer isn't answering at ${printer.host}. Check that it's on and on the same Wi-Fi. Its address may have changed too.")
                else -> {
                    val lines = status.info?.reasons.orEmpty().map { PrinterMessages.describe(it) } + status.device?.codes.orEmpty().map { c -> SupportCodes.find(c)?.let { "$c: ${it.meaning}. ${it.fix}" } ?: "Support code $c" }
                    if (lines.isEmpty()) Text("Ready") else lines.distinct().forEach { Text(it) }
                }
            }
            if (status.checked && !status.online) TextButton({ go(Route.FIND) }) { Text("Find it again") }
        }

        SectionTitle("Ink")
        if (status.inks.isEmpty()) Note(if (status.online) "The printer didn't report its ink over the network. On the printer, press Menu, then choose Setup and Estimated ink levels." else "The levels show here once the printer answers.")
        for (ink in status.inks) InkRow(ink, settings.europeanTanks)
        SectionTitle("Tank numbers")
        for (t in Tank.entries) Row(Modifier.fillMaxWidth()) { Text(t.label, Modifier.weight(1f)); Text(if (settings.europeanTanks) t.europe else t.us) }
        Toggle("Show European numbers", settings.europeanTanks) { on -> app.prefs.update { it.copy(europeanTanks = on) } }
        LinkRow(Icons.Default.ShoppingCart, "Look for ink online", "Searches the web for the tank set") {
            try { context.startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, if (settings.europeanTanks) "PGI-550 CLI-551 ink" else "PGI-250 CLI-251 ink")) } catch (_: ActivityNotFoundException) {}
        }
        SectionTitle("Printer check")
        Note("Everything the printer says about itself. If something doesn't work, copy this and pass it on.")
        val text = remember(status) { status.asText(printer) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Printer check", text)) }, enabled = status.checked) { Text("Copy") }
            OutlinedButton({ context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }, enabled = status.checked) { Text("Share") }
            TextButton({ details = !details }) { Text(if (details) "Hide" else "Show") }
        }
        if (status.checked) status.info?.let { i ->
            Note(if (i.saysDuplex) "It lists double-sided printing over Wi-Fi." else "It doesn't list double-sided printing over Wi-Fi.")
            Note(if (i.takesUrf) "It takes the page format this app sends." else "It doesn't list the page format this app sends.")
        }
        if (status.checked) Note(if (status.scanner != null) "The scanner answers." else "The scanner doesn't answer.")
        if (details) SelectionContainer { Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun InkRow(ink: InkLevel, european: Boolean) {
    val name = ink.tank?.label ?: ink.name
    val color = when (ink.tank) {
        Tank.CYAN -> Color(0xFF00A3D7); Tank.MAGENTA -> Color(0xFFD6317F); Tank.YELLOW -> Color(0xFFE8B400)
        Tank.BLACK, Tank.PIGMENT_BLACK -> MaterialTheme.colorScheme.onSurface; null -> MaterialTheme.colorScheme.primary
    }
    val level = ink.percent?.let { "$it%" } ?: when (ink.state) { InkState.FINE -> "Fine"; InkState.LOW -> "Low"; InkState.EMPTY -> "Empty"; InkState.UNKNOWN -> "Not reported" }
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = "$name ink, $level" }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f))
            Text(listOfNotNull(level, if (ink.state == InkState.LOW && ink.percent != null) "low" else if (ink.state == InkState.EMPTY && ink.percent != null) "empty" else null, ink.tank?.let { if (european) it.europe else it.us }).joinToString(", "), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            val part = ink.percent?.let { it / 100f } ?: when (ink.state) { InkState.FINE -> 1f; InkState.LOW -> 0.15f; else -> 0f }
            Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(color))
        }
    }
}

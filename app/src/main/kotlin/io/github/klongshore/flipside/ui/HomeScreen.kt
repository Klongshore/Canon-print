package io.github.klongshore.flipside.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.status.InkState
import io.github.klongshore.flipside.core.status.PrinterMessages
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.PrintState
import io.github.klongshore.flipside.scan.ScanState

private class Tile(val title: String, val text: String, val icon: ImageVector, val open: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(model: MainModel, go: (String) -> Unit) {
    val app = LocalContext.current.flipside
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    val status by app.status.report.collectAsStateWithLifecycle()
    val printing by app.printing.state.collectAsStateWithLifecycle()
    val scanning by app.scanning.state.collectAsStateWithLifecycle()
    val pages by app.scanning.pages.collectAsStateWithLifecycle()

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { model.import(it) }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.import(listOf(it)) } }

    val tiles = listOf(
        Tile("Print photos", "Pick one or many", Icons.Default.PhotoLibrary) { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        Tile("Print a document", "PDFs and picture files, also from Drive", Icons.Default.PictureAsPdf) { document.launch(arrayOf("application/pdf", "image/*")) },
        Tile("Print a web page", "Type or share a link", Icons.Default.Language) { model.webAddress = ""; go(Route.WEB) },
        Tile("Scan", "From the glass or the feeder", Icons.Default.Scanner) { go(Route.SCAN) },
        Tile("Copy", "With the printer's own scanner", Icons.Default.ContentCopy) { go(Route.COPY) },
        Tile("Camera page", "Straighten a photo of a page", Icons.Default.PhotoCamera) { go(Route.CAMERA) },
        Tile("Ink and status", "Levels, tank numbers, messages", Icons.Default.WaterDrop) { go(Route.STATUS) },
        Tile("Care and help", "Cleaning, Wi-Fi, error codes", Icons.Default.Build) { go(Route.HELP) },
    )

    Scaffold(topBar = {
        TopAppBar(title = { Text("Flipside Print") }, actions = { IconButton({ go(Route.SETTINGS) }) { Icon(Icons.Default.Settings, "Settings") } })
    }) { inner ->
        LazyVerticalGrid(
            GridCells.Adaptive(160.dp), Modifier.padding(inner).fillMaxSize(),
            contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                if (settings.printer == null) Panel(attention = true) {
                    Text("Find your printer", style = MaterialTheme.typography.titleLarge)
                    Text("Turn the MX920 on and connect this device to the same Wi-Fi.")
                    Button({ go(Route.FIND) }) { Text("Find printer") }
                } else PrinterCard(settings.printer!!.name, status) { go(Route.STATUS) }
            }
            if (printing.isBusy) item(span = { GridItemSpan(maxLineSpan) }) {
                Panel(attention = printing !is PrintState.Working) {
                    Text(when (val p = printing) {
                        is PrintState.Working -> "Printing ${p.title}"
                        is PrintState.TurnStack -> "Load the stack again to print the backs"
                        else -> "Printing stopped"
                    }, style = MaterialTheme.typography.titleMedium)
                    TextButton({ go(Route.PROGRESS) }) { Text("Open") }
                }
            }
            if (scanning is ScanState.Scanning) item(span = { GridItemSpan(maxLineSpan) }) {
                Panel { Text("Scanning", style = MaterialTheme.typography.titleMedium); TextButton({ go(Route.SCAN) }) { Text("Open") } }
            } else if (pages.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Panel {
                    Text(if (pages.size == 1) "1 scanned page is waiting" else "${pages.size} scanned pages are waiting", style = MaterialTheme.typography.titleMedium)
                    TextButton({ go(Route.PAGES) }) { Text("Save, share or print") }
                }
            }
            if (settings.printer != null && !settings.twoSidedTested) item(span = { GridItemSpan(maxLineSpan) }) {
                Panel(attention = true) {
                    Text("Try double-sided first", style = MaterialTheme.typography.titleLarge)
                    Text("One test sheet shows whether your MX920 turns paper over for this app, and sets the app up to match.")
                    Button({ go(Route.TEST) }) { Text("Start the test") }
                }
            }
            items(tiles.size) { i ->
                val t = tiles[i]
                Card(onClick = t.open, modifier = Modifier.height(132.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(14.dp).fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                        Icon(t.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                        Column {
                            Text(t.title, style = MaterialTheme.typography.titleMedium)
                            Text(t.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrinterCard(name: String, status: io.github.klongshore.flipside.data.StatusReport, open: () -> Unit) = Card(
    onClick = open, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
) {
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Print, null, Modifier.size(36.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            val low = status.inks.filter { it.state == InkState.LOW || it.state == InkState.EMPTY }
            Text(when {
                status.checking && !status.checked -> "Looking for it"
                !status.checked -> "Not checked yet"
                !status.online -> "Not answering. Is it on, and on this Wi-Fi?"
                status.info?.reasons?.isNotEmpty() == true -> PrinterMessages.describe(status.info.reasons.first())
                low.isNotEmpty() -> "Ready. Ink is low: ${low.joinToString { it.tank?.label ?: it.name }}"
                else -> "Ready"
            }, style = MaterialTheme.typography.bodyMedium)
        }
        if (status.checking) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

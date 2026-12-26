package io.github.klongshore.flipside.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.output.Tone
import io.github.klongshore.flipside.core.scan.*
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.scan.PageExport
import io.github.klongshore.flipside.scan.ScanPage
import io.github.klongshore.flipside.scan.ScanState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Original(val label: String) { DOCUMENT("Document"), PHOTO("Photo") }

@Composable
fun ScanScreen(back: () -> Unit, go: (String) -> Unit) {
    val app = LocalContext.current.flipside
    val runner = app.scanning
    val state by runner.state.collectAsStateWithLifecycle()
    val pages by runner.pages.collectAsStateWithLifecycle()
    val saved by app.prefs.settings.collectAsStateWithLifecycle()
    var original by rememberSaveable { mutableStateOf(Original.DOCUMENT) }
    var source by rememberSaveable { mutableStateOf(ScanSource.GLASS) }
    var size by rememberSaveable { mutableStateOf(ScanSize.LETTER) }
    var dpi by rememberSaveable { mutableIntStateOf(300) }
    var color by rememberSaveable { mutableStateOf(ScanColor.COLOR) }
    var binding by rememberSaveable { mutableStateOf(Duplex.LONG_EDGE) }
    var small by rememberSaveable { mutableStateOf(false) }
    val settings = ScanSettings(source, size, dpi, color, binding).checked()

    LaunchedEffect(state) {
        if (state is ScanState.Finished) { runner.acknowledge(); go(Route.PAGES) }
    }

    Page("Scan", back, bottom = {
        BottomAction {
            when (val s = state) {
                is ScanState.Scanning -> {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (s.stopping) "Stopping" else "Scanning page ${s.page + 1}")
                        LinearProgressIndicator({ s.part }, Modifier.fillMaxWidth())
                    }
                    OutlinedButton({ runner.cancel() }, enabled = !s.stopping) { Text("Stop") }
                }
                else -> {
                    if (pages.isNotEmpty()) TextButton({ go(Route.PAGES) }) { Text(if (pages.size == 1) "1 page" else "${pages.size} pages") }
                    if (saved.printer == null) Button({ go(Route.FIND) }) { Text("Choose printer") }
                    else Button({
                        val tone = when {
                            color == ScanColor.BLACK_WHITE -> Tone.BLACK_WHITE
                            original == Original.DOCUMENT -> Tone.DOCUMENT
                            else -> Tone.PHOTO
                        }
                        runner.scan(settings, tone, if (small) 45 else if (original == Original.PHOTO) 93 else 85)
                    }) { Icon(Icons.Default.Scanner, null); Spacer(Modifier.width(8.dp)); Text(if (pages.isEmpty()) "Scan" else "Scan more") }
                }
            }
        }
    }) {
        (state as? ScanState.Failed)?.let { Panel(attention = true) { Text(it.message); TextButton({ runner.acknowledge() }) { Text("OK") } } }
        SectionTitle("Original")
        Segments(Original.entries, original, { it.label }) { original = it; if (it == Original.PHOTO) { source = ScanSource.GLASS; if (color == ScanColor.BLACK_WHITE) color = ScanColor.COLOR } }
        Note(if (original == Original.DOCUMENT) "Whitens the paper and hides print showing through from the back." else "Keeps every shade as it is. Photos go on the glass, face down.")
        Choice("From", ScanSource.entries.filter { original == Original.DOCUMENT || !it.isFeeder }, settings.source, { it.label },
            note = if (settings.source.isFeeder) "Up to 35 sheets, face up" else "Face down, corner at the arrow") { source = it }
        Choice("Size", ScanSize.entries.filter { it.fits(settings.source) }, settings.size, { it.label }) { size = it }
        SectionTitle("Picture")
        Choice("Color", ScanColor.entries.filter { original == Original.DOCUMENT || it != ScanColor.BLACK_WHITE }, settings.color, { it.label }) { color = it }
        Choice("Resolution", ScanSettings.resolutions(settings.source, settings.size), settings.dpi, { "$it dpi" }, note = when {
            settings.dpi <= 150 -> "Quick, and fine for reading on a screen"
            settings.dpi == 300 -> "Good for documents and prints"
            settings.dpi == 600 -> "Fine detail, larger files"
            else -> "For enlarging small originals. This takes a while"
        }) { dpi = it }
        Toggle("Small files", small, note = "Compresses harder, for e-mail") { small = it }
        if (settings.source == ScanSource.FEEDER_BOTH_SIDES) Choice("Pages turn on the", listOf(Duplex.LONG_EDGE, Duplex.SHORT_EDGE), settings.binding, { if (it == Duplex.LONG_EDGE) "Long edge, like a book" else "Short edge, like a notepad" }) { binding = it }
        if (settings.source == ScanSource.GLASS) Note("For several pages from the glass, scan the first one and then choose Scan more. They all go into one PDF.")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PagesScreen(model: MainModel, back: () -> Unit, go: (String) -> Unit) {
    val context = LocalContext.current
    val runner = context.flipside.scanning
    val pages by runner.pages.collectAsStateWithLifecycle()
    // Saving goes on when the screen is left, so that no file ends up half written.
    val scope = context.flipside.scope
    var editing by remember { mutableStateOf<Int?>(null) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var sharing by rememberSaveable { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf(PageExport.defaultName()) }
    val snackbar = remember { SnackbarHostState() }

    fun work(done: String?, block: suspend () -> Unit) = scope.launch {
        working = true
        val result = runCatching { withContext(Dispatchers.IO) { block() } }
        working = false
        val text = result.exceptionOrNull()?.let { "That didn't work. ${if (it is OutOfMemoryError) "The page is too large for this device's memory." else "Check the free space and try again."}" } ?: done
        if (text != null) snackbar.showSnackbar(text)
    }
    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) work("Saved as a PDF") { PageExport.savePdf(context, runner, uri, name) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text(if (pages.size == 1) "1 page" else "${pages.size} pages") }, navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }, actions = {
                if (pages.isNotEmpty()) IconButton({ clearing = true }) { Icon(Icons.Default.Delete, "Delete all pages") }
            })
        },
        bottomBar = {
            BottomAction {
                if (working) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                val ready = pages.isNotEmpty() && !working
                OutlinedButton({ sharing = true }, enabled = ready) { Text("Share") }
                OutlinedButton({ model.openPages(pages) }, enabled = ready) { Text("Print") }
                Button({ saving = true }, enabled = ready) { Text("Save") }
            }
        },
    ) { inner ->
        LazyVerticalGrid(GridCells.Adaptive(140.dp), Modifier.padding(inner).fillMaxSize(), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(pages, key = { _, p -> p.page.jpeg.path }) { i, p ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PageThumb(p, "Page ${i + 1}") { editing = i }
                    Text("${i + 1}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                }
            }
            item {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ go(Route.SCAN) }) { Icon(Icons.Default.Scanner, null); Spacer(Modifier.width(8.dp)); Text("Scan more") }
                    TextButton({ go(Route.CAMERA) }) { Icon(Icons.Default.PhotoCamera, null); Spacer(Modifier.width(8.dp)); Text("Use camera") }
                    if (pages.isNotEmpty()) Note("Tap a page to crop, turn or move it.")
                }
            }
        }
    }

    editing?.let { i ->
        val p = pages.getOrNull(i)
        if (p == null) editing = null else CropDialog(p.picture, "Page ${i + 1} of ${pages.size}", { editing = null }, { changed -> runner.change(i) { it.copy(turns = changed.turns, crop = changed.crop) } }) {
            IconButton({ runner.move(i, i - 1); editing = i - 1 }, enabled = i > 0) { Icon(Icons.Default.ChevronLeft, "Move earlier") }
            IconButton({ runner.move(i, i + 1); editing = i + 1 }, enabled = i < pages.size - 1) { Icon(Icons.Default.ChevronRight, "Move later") }
            IconButton({ editing = null; runner.remove(i) }) { Icon(Icons.Default.Delete, "Delete page") }
        }
    }
    if (saving) AlertDialog({ saving = false }, title = { Text("Save") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
            Note("A PDF can go in any folder, including Google Drive and other cloud apps on this device. Pictures go in your gallery.")
        }
    }, confirmButton = { TextButton({ saving = false; savePdf.launch("${clean(name)}.pdf") }) { Text("PDF") } }, dismissButton = {
        TextButton({ saving = false; work("Saved in the gallery, in the album Flipside Print") { PageExport.saveJpegs(context, pages, clean(name)) } }) { Text("Pictures") }
    })
    if (sharing) AlertDialog({ sharing = false }, title = { Text("Share or e-mail") }, text = { Text("Send all pages as one PDF, or each page as a picture?") },
        confirmButton = { TextButton({ sharing = false; work(null) { PageExport.sharePdf(context, runner, clean(name)).let { withContext(Dispatchers.Main) { context.startActivity(it) } } } }) { Text("PDF") } },
        dismissButton = { TextButton({ sharing = false; work(null) { PageExport.shareJpegs(context, pages, clean(name)).let { withContext(Dispatchers.Main) { context.startActivity(it) } } } }) { Text("Pictures") } })
    if (clearing) AlertDialog({ clearing = false }, title = { Text("Delete all pages?") }, text = { Text("Pages you haven't saved are gone for good.") },
        confirmButton = { TextButton({ clearing = false; runner.clear(); back() }) { Text("Delete") } }, dismissButton = { TextButton({ clearing = false }) { Text("Keep") } })
}

private fun clean(name: String) = name.replace(Regex("""[\\/:*?"<>|\n]"""), " ").trim().ifEmpty { "Scan" }

@Composable
private fun PageThumb(p: ScanPage, label: String, onClick: () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, p) { value = withContext(Dispatchers.IO) { runCatching { PageExport.render(p.picture, 150e3) }.getOrNull() } }
    Box(Modifier.fillMaxWidth().aspectRatio(0.77f).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClickLabel = "Edit", onClick = onClick), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), label, Modifier.fillMaxSize().padding(6.dp).background(Color.Transparent), contentScale = ContentScale.Fit) } ?: CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

package io.github.klongshore.flipside.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.BitmapRenderer
import io.github.klongshore.flipside.print.PageSource
import io.github.klongshore.flipside.print.Picture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Draws the small pictures of the sheets, one at a time, from its own copy of the pages. */
class Previewer(private val source: PageSource) {
    private val lock = Mutex()
    private var closed = false

    suspend fun draw(plan: SidePlan, color: Boolean): Bitmap? = lock.withLock {
        withContext(Dispatchers.IO) { if (closed) null else runCatching { BitmapRenderer.preview(source, plan, color) }.getOrNull() }
    }
    suspend fun close() = lock.withLock { closed = true; runCatching { source.close() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintScreen(model: MainModel, back: () -> Unit) {
    val draft by model.draft.collectAsStateWithLifecycle()
    val app = LocalContext.current.flipside
    val saved by app.prefs.settings.collectAsStateWithLifecycle()
    val d = draft ?: return Page("Print", back) { Note("Nothing is open to print.") }
    var editing by remember { mutableStateOf<Int?>(null) }
    val more = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { model.import(it, add = true) }

    val sheets = SheetPlanner.plan((d.sizes.size + d.settings.pagesPerSide - 1) / d.settings.pagesPerSide, d.settings.duplex != Duplex.OFF)
    val total = sheets.size * d.settings.copies

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(d.title, maxLines = 1) }, navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }, actions = {
                if (!d.isPdf) IconButton({ more.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Icon(Icons.Default.AddPhotoAlternate, "Add pictures") }
            })
        },
        bottomBar = {
            BottomAction {
                Column(Modifier.weight(1f)) {
                    Text(if (total == 1) "1 sheet" else "$total sheets", style = MaterialTheme.typography.titleMedium)
                    Note("${d.settings.type.label}, ${if (d.settings.cassette == Cassette.UPPER) "upper" else "lower"} cassette")
                }
                Button({ model.print() }, enabled = !d.selected.isNullOrEmpty()) { Icon(Icons.Default.Print, null); Spacer(Modifier.width(8.dp)); Text(if (saved.printer == null) "Choose printer" else "Print") }
            }
        },
    ) { inner ->
        BoxWithConstraints(Modifier.padding(inner).fillMaxSize()) {
            if (maxWidth >= 720.dp) Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { Sheets(d, sheets, 460) { editing = it } }
                Column(Modifier.width(380.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp)) { Options(model, d) { editing = it } }
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Sheets(d, sheets, 300) { editing = it }
                Column(Modifier.padding(16.dp)) { Options(model, d) { editing = it } }
            }
        }
    }

    editing?.let { index ->
        val picture = d.pictures.getOrNull(index)
        if (picture == null) editing = null else PictureEditor(
            picture, index, d.pictures.size, onClose = { editing = null },
            onChange = { p -> model.edit { it.copy(pictures = it.pictures.mapIndexed { i, old -> if (i == index) p else old }) } },
            onMove = { to -> model.edit { it.copy(pictures = it.pictures.toMutableList().apply { add(to, removeAt(index)) }) }; editing = to },
            onRemove = { editing = null; if (d.pictures.size == 1) back() else model.edit { it.copy(pictures = it.pictures.filterIndexed { i, _ -> i != index }) } },
        )
    }
}

@Composable
private fun Sheets(d: Draft, sheets: List<Sheet>, tallest: Int, onPicture: (Int) -> Unit) {
    val pages = d.selected.orEmpty()
    // The same files stay open while only the settings change.
    val previewer by produceState<Previewer?>(null, d.pdf, d.pictures, d.range) {
        val p = withContext(Dispatchers.IO) { runCatching { d.open() }.getOrNull() }?.let { Previewer(it) }
        value = p
        // Closing waits for a drawing in progress, so it mustn't hold up the screen.
        awaitDispose { if (p != null) CoroutineScope(Dispatchers.IO).launch { p.close() } }
    }
    if (pages.isEmpty()) { Box(Modifier.fillMaxWidth().height(tallest.dp), contentAlignment = Alignment.Center) { Note("Check the page range") }; return }
    val sides = remember(d.sizes, d.settings) { Placement.sides(d.sizes, d.settings, PREVIEW_DPI) }
    // As large as fits, with the front and back of one sheet in view together.
    BoxWithConstraints { val shown = d.settings.paper.run { minOf(tallest.toFloat(), (maxWidth.value - 48) / (if (d.settings.duplex != Duplex.OFF) 2 else 1) * this.height / this.width).toInt() }
    LazyRow(contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(28.dp), modifier = Modifier.fillMaxWidth()) {
        itemsIndexed(sheets) { i, sheet ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SidePreview(previewer, sheet.front?.let { sides.getOrNull(it) }, d, shown, "Sheet ${i + 1}, front", onPicture)
                    if (d.settings.duplex != Duplex.OFF) SidePreview(previewer, sheet.back?.let { sides.getOrNull(it) }, d, shown, "Sheet ${i + 1}, back", onPicture)
                }
                Text(if (d.settings.duplex != Duplex.OFF) "Sheet ${i + 1}: front and back" else "Sheet ${i + 1}", style = MaterialTheme.typography.labelLarge)
            }
        }
    } }
}

@Composable
private fun SidePreview(previewer: Previewer?, plan: SidePlan?, d: Draft, height: Int, label: String, onPicture: (Int) -> Unit) {
    val paper = d.settings.paper
    val bitmap by produceState<Bitmap?>(null, previewer, plan, d.settings.color) { value = if (plan != null) previewer?.draw(plan, d.settings.color) else null }
    val picture = plan?.cells?.firstOrNull()?.source?.takeIf { !d.isPdf }
    Box(
        Modifier.height(height.dp).aspectRatio(paper.width.toFloat() / paper.height).shadow(3.dp).background(Color.White).border(0.5.dp, Color(0xFFCBC8C0))
            .then(if (picture != null) Modifier.clickable(onClickLabel = "Edit this picture") { onPicture(picture) } else Modifier)
            .semantics { contentDescription = if (plan == null) "$label, blank" else label },
        contentAlignment = Alignment.Center,
    ) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        if (plan == null) Text("Blank", color = Color(0xFF7A7D7B))
        else if (bitmap == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

private const val PREVIEW_DPI = 80

@Composable
private fun Options(model: MainModel, d: Draft, onPicture: (Int) -> Unit) {
    val s = d.settings
    d.notes.forEach { Panel(attention = true) { Text(it) } }
    DuplexChoice(s) { v -> model.settings { it.copy(duplex = v, type = if (v != Duplex.OFF && it.type != PaperType.PLAIN && it.paper in PaperType.PLAIN.sizes) PaperType.PLAIN else it.type, borderless = false) } }
    Stepper("Copies", s.copies, 1..99) { v -> model.settings { it.copy(copies = v) } }
    if (d.isPdf && d.pdfPages.size > 1) OutlinedTextField(
        d.range, { v -> model.edit { it.copy(range = v) } }, Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true,
        label = { Text("Pages") }, placeholder = { Text("All ${d.pdfPages.size}") }, isError = d.selected == null,
        supportingText = { Text(if (d.selected == null) "This document has pages 1 to ${d.pdfPages.size}." else "For example 1-3, 5") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
    )
    PaperChoices(s) { change -> model.settings(change) }
    ColorAndQuality(s) { change -> model.settings(change) }
    if (d.isPdf) {
        Choice("Size on paper", Scaling.entries, s.scaling, { when (it) { Scaling.FIT -> "Fit inside the margins"; Scaling.FILL -> "Fill and trim the edges"; Scaling.ACTUAL -> "Actual size" } }) { v -> model.settings { it.copy(scaling = v) } }
    } else {
        Choice("Picture on paper", listOf(Scaling.FIT, Scaling.FILL), if (s.scaling == Scaling.ACTUAL) Scaling.FIT else s.scaling, { if (it == Scaling.FIT) "Show all of it" else "Fill the page and trim" }) { v -> model.settings { it.copy(scaling = v) } }
        TextButton({ onPicture(0) }) { Icon(Icons.Default.Crop, null); Spacer(Modifier.width(8.dp)); Text("Crop, turn or reorder") }
    }
    Choice("Per side", listOf(1, 2, 4), s.pagesPerSide, { if (it == 1) "1 page" else "$it pages" }) { v -> model.settings { it.copy(pagesPerSide = v) } }
}

@Composable
fun DuplexChoice(s: PrintSettings, onChange: (Duplex) -> Unit) = Column(Modifier.padding(bottom = 4.dp)) {
    Text("Sides", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 8.dp))
    Segments(Duplex.entries, s.duplex, { when (it) { Duplex.OFF -> "One side"; Duplex.LONG_EDGE -> "Both, long edge"; Duplex.SHORT_EDGE -> "Both, short edge" } }, enabled = { it == Duplex.OFF || s.paper.duplex }, onSelect = onChange)
    Spacer(Modifier.height(4.dp))
    Note(when {
        !s.paper.duplex -> "The printer can't turn ${s.paper.label} over."
        s.duplex == Duplex.LONG_EDGE -> "Tall pages turn like a book. Plain paper only."
        s.duplex == Duplex.SHORT_EDGE -> "Tall pages flip up like a notepad, and wide pages turn like a book. Plain paper only."
        else -> "Double-sided works on plain Letter, A4, A5 and B5."
    })
}

@Composable
fun PaperChoices(s: PrintSettings, change: ((PrintSettings) -> PrintSettings) -> Unit) {
    val app = LocalContext.current.flipside
    Choice("Paper size", PaperSize.entries, s.paper, { it.label }) { v ->
        change { old ->
            val type = if (v in old.type.sizes) old.type else app.prefs.now.photoType.takeIf { t -> v in t.sizes } ?: PaperType.entries.first { t -> v in t.sizes }
            old.copy(paper = v, type = type)
        }
    }
    Choice("Paper type", PaperType.entries.filter { s.paper in it.sizes }, s.type, { it.label }, note = "Load it in the ${if (s.cassette == Cassette.UPPER) "upper" else "lower"} cassette, print side down") { v -> change { it.copy(type = v) } }
    if (s.type.borderless && s.paper.borderless) Toggle("Borderless", s.borderless, enabled = s.duplex == Duplex.OFF) { on -> change { it.copy(borderless = on, scaling = if (on) Scaling.FILL else it.scaling) } }
}

@Composable
fun ColorAndQuality(s: PrintSettings, change: ((PrintSettings) -> PrintSettings) -> Unit) {
    Choice("Ink", listOf(true, false), s.color, { if (it) "Color" else "Black and white" }) { v -> change { it.copy(color = v) } }
    Choice("Quality", Quality.entries.filter { it != Quality.DRAFT || s.type == PaperType.PLAIN }, s.quality, { it.label }) { v -> change { it.copy(quality = v) } }
}

@Composable
private fun PictureEditor(p: Picture, index: Int, count: Int, onClose: () -> Unit, onChange: (Picture) -> Unit, onMove: (Int) -> Unit, onRemove: () -> Unit) = CropDialog(
    p, "Picture ${index + 1} of $count", onClose, { onChange(it) },
) {
    IconButton({ onMove(index - 1) }, enabled = index > 0) { Icon(Icons.Default.ChevronLeft, "Move earlier") }
    IconButton({ onMove(index + 1) }, enabled = index < count - 1) { Icon(Icons.Default.ChevronRight, "Move later") }
    IconButton(onRemove) { Icon(Icons.Default.Delete, "Remove") }
}

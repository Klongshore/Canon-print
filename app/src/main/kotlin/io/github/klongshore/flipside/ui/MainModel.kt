package io.github.klongshore.flipside.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.core.scan.ScanSize
import io.github.klongshore.flipside.core.scan.ScanSource
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.*
import io.github.klongshore.flipside.scan.ScanPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** The choices on the copy screen. [size] is a percentage, or one of the two constants. */
data class CopyChoices(
    val print: PrintSettings, val notes: List<String> = emptyList(),
    val source: ScanSource = ScanSource.GLASS, val original: ScanSize = ScanSize.LETTER,
    val density: Int = 0, val size: Int = FIT, val percent: Int = 100,
) {
    companion object { const val FIT = 0; const val CUSTOM = -1 }
}

/** What's about to be printed: some pictures, or one PDF. */
data class Draft(
    val title: String,
    val pictures: List<Picture> = emptyList(),
    val pdf: File? = null,
    val pdfPages: List<SourceSize> = emptyList(),
    val settings: PrintSettings,
    val range: String = "",
    val notes: List<String> = emptyList(),
) {
    val isPdf get() = pdf != null
    val selected: List<Int>? get() = if (isPdf) PageRange.parse(range, pdfPages.size) else pictures.indices.toList()
    val sizes: List<SourceSize> get() = if (isPdf) selected.orEmpty().map { pdfPages[it] } else pictures.map { it.size }

    fun open(): PageSource = if (pdf != null) PdfSource(pdf).let { all -> selected?.let { SelectedPages(all, it) } ?: all } else PictureSource(pictures)
}

class MainModel(app: Application) : AndroidViewModel(app) {
    private val flipside = app.flipside
    private val draftState = MutableStateFlow<Draft?>(null)
    val draft = draftState.asStateFlow()
    private val messageState = MutableStateFlow<String?>(null)
    val message = messageState.asStateFlow()
    private val importingState = MutableStateFlow(false)
    val importing = importingState.asStateFlow()

    /** Where the last share or notification wants to go. */
    private val routeState = MutableStateFlow<String?>(null)
    val route = routeState.asStateFlow()
    var webAddress: String = ""

    /** Kept here so that turning the device in the middle of a copy changes nothing. */
    var copy by mutableStateOf(CopyChoices(flipside.prefs.now.print.copy(duplex = Duplex.OFF)))

    fun say(text: String?) { messageState.value = text }
    fun routeTaken() { routeState.value = null }

    fun handle(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= 33) {
                    if (intent.action == Intent.ACTION_SEND) listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
                    else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                } else {
                    @Suppress("DEPRECATION")
                    if (intent.action == Intent.ACTION_SEND) listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)) else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                }
                val link = intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Regex("""https?://\S+""").find(it)?.value }
                when {
                    uris.isNotEmpty() -> import(uris)
                    link != null -> { webAddress = link; routeState.value = Route.WEB }
                    else -> say("Flipside Print can take pictures, PDFs and web links. For other files, open them in their own app and tap Print there.")
                }
            }
            Intent.ACTION_VIEW -> intent.data?.let { import(listOf(it)) }
            SHOW -> routeState.value = Route.PROGRESS
        }
    }

    /** Copies the files in and opens the print screen. With [add], pictures join the ones already there. */
    fun import(uris: List<Uri>, add: Boolean = false) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            importingState.value = true
            try {
                val context = getApplication<Application>()
                val first = uris[0]
                val name = Imports.name(context, first)?.substringBeforeLast('.') ?: "Document"
                val files = withContext(Dispatchers.IO) { uris.map { Imports.copy(context, it) } }
                if (uris.size == 1 && withContext(Dispatchers.IO) { isPdf(files[0]) }) {
                    openPdf(files[0], name)
                } else {
                    val pictures = withContext(Dispatchers.IO) { files.mapNotNull { Picture.of(it) } }
                    if (pictures.size < files.size) say(when {
                        pictures.isEmpty() -> "That file isn't a picture or PDF this app can print. Open it in its own app and tap Print there."
                        else -> "${files.size - pictures.size} of the files couldn't be read as pictures."
                    })
                    if (pictures.isNotEmpty()) {
                        val old = draftState.value
                        if (add && old != null && !old.isPdf) setDraft(old.copy(pictures = old.pictures + pictures))
                        else openPictures(if (pictures.size == 1) name else "${pictures.size} pictures", pictures)
                    }
                }
            } catch (_: IOException) {
                say("That file couldn't be opened. If it's in the cloud, download it first.")
            } finally {
                importingState.value = false
            }
        }
    }

    private fun isPdf(file: File) = file.inputStream().use { i -> ByteArray(1024).let { b -> val n = i.read(b); n > 4 && String(b, 0, n, Charsets.ISO_8859_1).contains("%PDF-") } }

    suspend fun openPdf(file: File, name: String, settings: PrintSettings = flipside.prefs.now.print, show: Boolean = true) {
        val pages = try { withContext(Dispatchers.IO) { PdfSource(file).use { it.sizes } } } catch (_: SecurityException) {
            say("This PDF is protected with a password. Open it in the app that has the password and print from there."); return
        } catch (_: Exception) { say("This PDF can't be read."); return }
        setDraft(Draft(name, pdf = file, pdfPages = pages, settings = settings.copy(scaling = Scaling.FIT)))
        if (show) routeState.value = Route.PRINT
    }

    private fun openPictures(name: String, pictures: List<Picture>) {
        setDraft(Draft(name, pictures, settings = flipside.prefs.now.print.copy(scaling = Scaling.FIT)))
        routeState.value = Route.PRINT
    }

    /** Prints scanned or photographed pages through the usual print screen. */
    fun openPages(pages: List<ScanPage>) {
        viewModelScope.launch {
            importingState.value = true
            try {
                // The print gets its own copies, so deleting the scans can't break it.
                openPictures("Scanned pages", withContext(Dispatchers.IO) { pages.map { p -> p.picture.copy(file = p.page.jpeg.copyTo(Imports.newFile(getApplication(), ".jpg"))) } })
            } catch (_: IOException) {
                say("The pages couldn't be opened. Check the free space.")
            } finally {
                importingState.value = false
            }
        }
    }

    fun settings(change: (PrintSettings) -> PrintSettings) = draftState.update { d ->
        d?.let { val (s, notes) = change(it.settings).checked(); it.copy(settings = s, notes = notes) }
    }

    fun edit(change: (Draft) -> Draft) = draftState.update { it?.let(change) }
    private fun setDraft(d: Draft) { val (s, notes) = d.settings.checked(); draftState.value = d.copy(settings = s, notes = notes) }

    /** Starts printing and remembers these choices for next time. */
    fun print() {
        val d = draftState.value ?: return
        if (d.selected.isNullOrEmpty()) { say("Check the page range. This document has ${d.pdfPages.size} pages."); return }
        if (flipside.prefs.now.printer == null) { routeState.value = Route.FIND; return }
        flipside.prefs.update { s ->
            val keep = d.settings.copy(copies = 1, scaling = Scaling.FIT, scalePercent = 100, borderless = false, pagesPerSide = 1)
            if (d.settings.type.isPhoto) s.copy(photoType = d.settings.type) else if (d.settings.type == PaperType.PLAIN) s.copy(print = keep) else s
        }
        flipside.printing.start(PrintRequest(d.title, d.settings) { d.open() })
        routeState.value = Route.PROGRESS
    }

    init { viewModelScope.launch(Dispatchers.IO) { Imports.tidy(app) } }

    companion object { const val SHOW = "io.github.klongshore.flipside.SHOW_PROGRESS" }
}

object Route {
    const val HOME = "home"
    const val FIND = "find"
    const val PRINT = "print"
    const val PROGRESS = "progress"
    const val WEB = "web"
    const val SCAN = "scan"
    const val PAGES = "pages"
    const val COPY = "copy"
    const val STATUS = "status"
    const val TEST = "test"
    const val HELP = "help"
    const val SETTINGS = "settings"
    const val CAMERA = "camera"
}

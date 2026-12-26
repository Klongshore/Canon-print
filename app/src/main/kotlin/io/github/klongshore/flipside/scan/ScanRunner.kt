package io.github.klongshore.flipside.scan

import android.content.Context
import android.os.PowerManager
import io.github.klongshore.flipside.core.output.Crop
import io.github.klongshore.flipside.core.output.PdfPage
import io.github.klongshore.flipside.core.output.PdfWriter
import io.github.klongshore.flipside.core.output.ScanStore
import io.github.klongshore.flipside.core.output.ScannedPage
import io.github.klongshore.flipside.core.output.Tone
import io.github.klongshore.flipside.core.scan.FeederEmpty
import io.github.klongshore.flipside.core.scan.PixmaScanner
import io.github.klongshore.flipside.core.scan.ScanCancelled
import io.github.klongshore.flipside.core.scan.ScanSettings
import io.github.klongshore.flipside.core.scan.ScannerBusy
import io.github.klongshore.flipside.data.Prefs
import io.github.klongshore.flipside.print.Picture
import io.github.klongshore.flipside.service.WorkService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** One scanned or photographed page and the changes made to it since. */
data class ScanPage(val page: ScannedPage, val turns: Int = 0, val crop: Crop = Crop()) {
    val picture get() = Picture(page.jpeg, page.width, page.height, turns, crop, page.dpi)
}

sealed interface ScanState {
    data object Idle : ScanState
    data class Scanning(val page: Int, val part: Float, val stopping: Boolean = false) : ScanState
    data class Failed(val message: String) : ScanState
    /** [added] pages came in with the last scan. */
    data class Finished(val added: Int, val stopped: Boolean = false) : ScanState
}

/** Runs scans and keeps the pages that come out of them. */
class ScanRunner(
    private val context: Context, private val prefs: Prefs, private val scope: CoroutineScope, private val folder: File,
    /** Whether pages from before the app was closed come back. */
    keep: Boolean = true,
) {
    private val current = MutableStateFlow<ScanState>(ScanState.Idle)
    val state = current.asStateFlow()
    private val list = MutableStateFlow(if (keep) existing() else emptyList())
    val pages = list.asStateFlow()
    private var scanner: PixmaScanner? = null

    /** Pages from before the app was closed. */
    private fun existing(): List<ScanPage> = folder.listFiles { f -> f.extension == "jpg" }.orEmpty().sortedBy { it.name }.mapNotNull { f ->
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) null else ScanPage(ScannedPage(f, o.outWidth, o.outHeight, if (isGray(f)) 1 else 3, dpiOf(f)))
    }

    fun scan(settings: ScanSettings, tone: Tone, quality: Int) {
        if (scanner != null) return
        if (!free.compareAndSet(true, false)) { current.value = ScanState.Failed("The scanner is busy with another scan. Wait for it to finish."); return }
        val printer = prefs.now.printer ?: run { free.set(true); current.value = ScanState.Failed("Choose your printer first."); return }
        val s = settings.checked()
        val before = list.value.size
        current.value = ScanState.Scanning(0, 0f)
        val job = PixmaScanner(printer.host, printer.canonPortOffset, prefs.now.reconnectBetweenPages)
        scanner = job
        WorkService.start(context)
        scope.launch {
            val lock = context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flipside:scan")
            runCatching { lock?.acquire(60 * 60 * 1000L) }
            val store = ScanStore(folder, s.dpi, quality, tone,
                progress = { page, part -> current.update { if (it is ScanState.Scanning) it.copy(page = page, part = part) else it } },
                finished = { page -> list.update { it + ScanPage(page) } })
            current.value = try {
                withContext(Dispatchers.IO) { job.scan(s, store) }
                ScanState.Finished(list.value.size - before)
            } catch (e: Exception) {
                val got = list.value.size - before
                val kept = if (got > 0) " The $got finished ${if (got == 1) "page is" else "pages are"} kept." else ""
                when (e) {
                    is ScanCancelled -> if (e.message == ScanCancelled().message) (if (got > 0) ScanState.Finished(got, stopped = true) else ScanState.Idle) else ScanState.Failed(e.message + kept)
                    is FeederEmpty -> ScanState.Failed("There's no paper in the feeder. Load it face up and try again.")
                    is ScannerBusy -> ScanState.Failed(e.message + kept)
                    is java.net.ConnectException -> ScanState.Failed("The scanner refused the connection. An earlier scan may still be open. Turn the printer off and on, then try again.$kept")
                    is java.net.SocketTimeoutException -> ScanState.Failed("The scanner didn't answer. Check that the printer is on and on the same Wi-Fi.$kept")
                    is IOException -> ScanState.Failed("The scan broke off: ${e.message ?: "the connection was lost"}.$kept")
                    else -> throw e
                }
            } finally {
                store.abandon()
                scanner = null
                free.set(true)
                runCatching { if (lock?.isHeld == true) lock.release() }
            }
        }
    }

    /** The page on the glass or in the feeder is finished off first; the scanner can't stop in the middle of a block. */
    fun cancel() {
        current.update { if (it is ScanState.Scanning) it.copy(stopping = true) else it }
        scanner?.cancel()
    }

    fun acknowledge() { if (current.value !is ScanState.Scanning) current.value = ScanState.Idle }

    /** Adds a page from the camera. */
    fun add(page: ScannedPage) { list.update { it + ScanPage(page) } }
    fun newPageFile(): File { folder.mkdirs(); return File(folder, "camera-${System.currentTimeMillis()}.jpg") }

    fun change(index: Int, edit: (ScanPage) -> ScanPage) = list.update { l -> l.mapIndexed { i, p -> if (i == index) edit(p) else p } }
    fun move(from: Int, to: Int) = list.update { l -> if (to !in l.indices) l else l.toMutableList().apply { add(to, removeAt(from)) } }
    fun remove(index: Int) { list.value.getOrNull(index)?.page?.jpeg?.delete(); list.update { l -> l.filterIndexed { i, _ -> i != index } } }
    fun clear() { list.value.forEach { it.page.jpeg.delete() }; list.value = emptyList(); acknowledge() }

    /** Hands the pages over to a print, which needs their files for as long as it runs. */
    fun release(): List<ScanPage> = list.value.also { list.value = emptyList(); acknowledge() }

    fun writePdf(out: OutputStream, title: String) = PdfWriter.write(out, list.value.map {
        PdfPage(it.page.jpeg, it.page.width, it.page.height, it.page.channels, it.page.dpi, it.turns, it.crop)
    }, title)

    private companion object {
        /** There is one scanner, however many screens want it. */
        val free = java.util.concurrent.atomic.AtomicBoolean(true)

        /** Reads the number of colours out of the JPEG's own header. */
        fun isGray(file: File): Boolean = frame(file)?.let { it[7].toInt() == 1 } ?: false

        fun dpiOf(file: File): Int = file.inputStream().use { input ->
            val head = ByteArray(18)
            if (input.read(head) == 18 && head[6] == 'J'.code.toByte() && head[13].toInt() == 1) ((head[14].toInt() and 255) shl 8) or (head[15].toInt() and 255) else 0
        }.let { if (it in 50..4800) it else 300 }

        private fun frame(file: File): ByteArray? = java.io.DataInputStream(file.inputStream().buffered()).use { input ->
            runCatching {
                input.readUnsignedShort()
                while (true) {
                    val marker = input.readUnsignedShort()
                    val body = ByteArray(input.readUnsignedShort() - 2).also { input.readFully(it) }
                    if (marker in 0xffc0..0xffc2) return@runCatching byteArrayOf(0, 0) + body
                }
                @Suppress("UNREACHABLE_CODE") null
            }.getOrNull()
        }
    }
}

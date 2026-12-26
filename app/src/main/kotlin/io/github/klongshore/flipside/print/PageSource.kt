package io.github.klongshore.flipside.print

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import io.github.klongshore.flipside.core.layout.Affine
import io.github.klongshore.flipside.core.layout.Cell
import io.github.klongshore.flipside.core.layout.SourceSize
import io.github.klongshore.flipside.core.output.Crop
import java.io.Closeable
import java.io.File
import kotlin.math.hypot
import kotlin.math.sqrt

fun Affine.toMatrix() = Matrix().also {
    it.setValues(floatArrayOf(a.toFloat(), c.toFloat(), tx.toFloat(), b.toFloat(), d.toFloat(), ty.toFloat(), 0f, 0f, 1f))
}

/** Pages or pictures that can be drawn anywhere on a sheet. Used by one thread at a time. */
interface PageSource : Closeable {
    val sizes: List<SourceSize>
    /** Pictures look the same at half the resolution and print several times faster. */
    val isPictures: Boolean

    /** Draws [cell] onto a white [bitmap] whose top left corner is ([left], [top]) of the sheet. */
    fun draw(bitmap: Bitmap, cell: Cell, left: Int, top: Int)
}

/** A picture with the changes made to it: first the crop, then quarter turns to the right. */
data class Picture(val file: File, val width: Int, val height: Int, val turns: Int = 0, val crop: Crop = Crop(), val dpi: Int = 0) {
    val croppedWidth get() = width * (crop.right - crop.left)
    val croppedHeight get() = height * (crop.bottom - crop.top)
    val size: SourceSize get() = if (turns % 2 == 0) SourceSize(croppedWidth, croppedHeight, dpi.toDouble()) else SourceSize(croppedHeight, croppedWidth, dpi.toDouble())

    /** From pixels of the file to the cropped and turned picture. */
    fun transform(): Affine {
        val cropped = Affine.translate(-crop.left * width, -crop.top * height)
        val w = croppedWidth
        val h = croppedHeight
        return cropped.then(when (Math.floorMod(turns, 4)) {
            1 -> Affine(0.0, 1.0, -1.0, 0.0, h, 0.0)
            2 -> Affine(-1.0, 0.0, 0.0, -1.0, w, h)
            3 -> Affine(0.0, -1.0, 1.0, 0.0, 0.0, w)
            else -> Affine.IDENTITY
        })
    }

    companion object {
        /** Reads the size as the picture is meant to be seen, or returns null if it isn't a picture. */
        fun of(file: File, dpi: Int = 0): Picture? = runCatching {
            var picture: Picture? = null
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                picture = Picture(file, info.size.width, info.size.height, dpi = dpi)
                decoder.setTargetSize(8, 8)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            picture
        }.getOrNull()

        fun decode(file: File, maxPixels: Double): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val pixels = info.size.width.toDouble() * info.size.height
            if (pixels > maxPixels) {
                val s = sqrt(maxPixels / pixels)
                decoder.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
            }
        }
    }
}

class PictureSource(private val pictures: List<Picture>) : PageSource {
    override val sizes = pictures.map { it.size }
    override val isPictures = true
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG or Paint.ANTI_ALIAS_FLAG)

    private class Decoded(val file: File, val wanted: Double, val bitmap: Bitmap)
    private val recent = ArrayDeque<Decoded>()

    override fun draw(bitmap: Bitmap, cell: Cell, left: Int, top: Int) {
        val picture = pictures[cell.source]
        // Decode at about the size it's printed at; more would only cost memory.
        val scale = hypot(cell.transform.a, cell.transform.b)
        val wanted = (picture.width * scale * picture.height * scale * 1.3).coerceIn(10_000.0, MAX_PIXELS)
        val image = decoded(picture, wanted)
        val transform = Affine(picture.width.toDouble() / image.width, 0.0, 0.0, picture.height.toDouble() / image.height, 0.0, 0.0)
            .then(picture.transform()).then(cell.transform).then(Affine.translate(-left.toDouble(), -top.toDouble()))
        Canvas(bitmap).run {
            clipRect(cell.clipRect(left, top))
            // The crop is its own clip, since the whole file is what gets drawn.
            val shown = cell.transform.let { t -> io.github.klongshore.flipside.core.layout.Box(0.0, 0.0, picture.size.width, picture.size.height).map(t) }
            clipRect(RectF((shown.left - left).toFloat(), (shown.top - top).toFloat(), (shown.right - left).toFloat(), (shown.bottom - top).toFloat()))
            drawBitmap(image, transform.toMatrix(), paint)
        }
    }

    private fun decoded(picture: Picture, wanted: Double): Bitmap {
        recent.firstOrNull { it.file == picture.file && it.wanted >= wanted * 0.9 }?.let { return it.bitmap }
        recent.filter { it.file == picture.file }.forEach { recent.remove(it); it.bitmap.recycle() }
        var used = recent.sumOf { it.bitmap.width.toDouble() * it.bitmap.height }
        while (recent.isNotEmpty() && used + wanted > MAX_PIXELS * 1.2) {
            recent.removeFirst().bitmap.run { used -= width.toDouble() * height; recycle() }
        }
        return Picture.decode(picture.file, wanted).also { recent.addLast(Decoded(picture.file, wanted, it)) }
    }

    override fun close() { recent.forEach { it.bitmap.recycle() }; recent.clear() }

    private companion object { const val MAX_PIXELS = 20e6 }
}

class PdfSource(file: File) : PageSource {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
    private var open: Pair<Int, PdfRenderer.Page>? = null
    override val sizes: List<SourceSize> = List(renderer.pageCount) { i -> renderer.openPage(i).use { SourceSize(it.width.toDouble(), it.height.toDouble(), 72.0) } }
    override val isPictures = false

    override fun draw(bitmap: Bitmap, cell: Cell, left: Int, top: Int) {
        val clip = Rect().also { cell.clipRect(left, top).round(it) }
        if (!clip.intersect(0, 0, bitmap.width, bitmap.height)) return
        val transform = cell.transform.then(Affine.translate(-left.toDouble(), -top.toDouble()))
        val page = page(cell.source)
        if (Build.VERSION.SDK_INT >= 35) page.render(bitmap, clip, transform.toMatrix(), withNotes())
        else page.render(bitmap, clip, transform.toMatrix(), PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
    }

    /** Newer Android can also draw notes and highlights that were added to the document. */
    @RequiresApi(35)
    private fun withNotes() = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_PRINT)
        .setRenderFlags(RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS).build()

    /** Whether a page has anything drawn within [x] points of its left or right edge, or [y] of its top or bottom. */
    fun reachesEdge(x: Double, y: Double): Boolean = sizes.indices.any { i ->
        val w = sizes[i].width.toInt().coerceIn(1, 2000); val h = sizes[i].height.toInt().coerceIn(1, 2000)
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        try {
            page(i).render(small, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            val pixels = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
            val side = if (w <= h) x.toInt() else y.toInt(); val end = if (w <= h) y.toInt() else x.toInt()
            pixels.indices.any { p ->
                (p % w < side || p % w >= w - side || p / w < end || p / w >= h - end) && pixels[p].let { minOf(Color.red(it), Color.green(it), Color.blue(it)) < 235 }
            }
        } finally { small.recycle() }
    }

    private fun page(index: Int): PdfRenderer.Page {
        open?.let { (i, page) -> if (i == index) return page; page.close(); open = null }
        return renderer.openPage(index).also { open = index to it }
    }

    override fun close() {
        open?.second?.close(); open = null
        renderer.close(); descriptor.close()
    }
}

/** Some of the pages of another source, for a page range. */
class SelectedPages(private val all: PageSource, private val pages: List<Int>) : PageSource {
    override val sizes = pages.map { all.sizes[it] }
    override val isPictures = all.isPictures
    override fun draw(bitmap: Bitmap, cell: Cell, left: Int, top: Int) = all.draw(bitmap, cell.copy(source = pages[cell.source]), left, top)
    override fun close() = all.close()
}

private fun Cell.clipRect(left: Int, top: Int) = RectF((clip.left - left).toFloat(), (clip.top - top).toFloat(), (clip.right - left).toFloat(), (clip.bottom - top).toFloat())

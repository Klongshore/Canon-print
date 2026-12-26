package io.github.klongshore.flipside.scan

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import io.github.klongshore.flipside.print.Picture
import io.github.klongshore.flipside.print.toMatrix
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object PageExport {
    fun defaultName(): String = "Scan " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss"))

    /** The page as a JPEG with its crop and turns applied. An unchanged page is copied as it is. */
    private fun writeJpeg(p: ScanPage, to: File) {
        if (p.turns % 4 == 0 && p.crop.isWhole) { p.page.jpeg.copyTo(to, overwrite = true); return }
        render(p.picture, 60e6).let { b -> to.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }; b.recycle() }
    }

    fun render(picture: Picture, maxPixels: Double): Bitmap {
        val image = Picture.decode(picture.file, maxPixels)
        val s = image.width.toDouble() / picture.width
        val out = Bitmap.createBitmap((picture.size.width * s).toInt().coerceAtLeast(1), (picture.size.height * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val back = io.github.klongshore.flipside.core.layout.Affine.scale(1 / s).then(picture.transform()).then(io.github.klongshore.flipside.core.layout.Affine.scale(s))
        Canvas(out).drawBitmap(image, back.toMatrix(), Paint(Paint.FILTER_BITMAP_FLAG))
        image.recycle()
        return out
    }

    private fun shareFolder(context: Context) = File(context.cacheDir, "share/${System.currentTimeMillis()}").apply { mkdirs() }

    fun sharePdf(context: Context, runner: ScanRunner, name: String): Intent {
        val file = File(shareFolder(context), "$name.pdf")
        file.outputStream().buffered().use { runner.writePdf(it, name) }
        return send(context, listOf(file), "application/pdf")
    }

    fun shareJpegs(context: Context, pages: List<ScanPage>, name: String): Intent {
        val folder = shareFolder(context)
        val files = pages.mapIndexed { i, p -> File(folder, if (pages.size == 1) "$name.jpg" else "$name ${i + 1}.jpg").also { writeJpeg(p, it) } }
        return send(context, files, "image/jpeg")
    }

    private fun send(context: Context, files: List<File>, type: String): Intent {
        val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) }
        val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        intent.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = android.content.ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        return Intent.createChooser(intent, null)
    }

    /** Puts the pages in the gallery, in an album named after the app. */
    fun saveJpegs(context: Context, pages: List<ScanPage>, name: String) {
        val folder = shareFolder(context)
        pages.forEachIndexed { i, p ->
            val file = File(folder, "$i.jpg")
            writeJpeg(p, file)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, if (pages.size == 1) "$name.jpg" else "$name ${i + 1}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Flipside Print")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("The gallery didn't take the picture")
            (resolver.openOutputStream(uri) ?: throw IOException("The gallery didn't take the picture")).use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }
        folder.deleteRecursively()
    }

    fun savePdf(context: Context, runner: ScanRunner, to: Uri, name: String) {
        (context.contentResolver.openOutputStream(to, "wt") ?: throw IOException("The file couldn't be opened")).buffered().use { runner.writePdf(it, name) }
    }
}

package io.github.klongshore.flipside.print

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Files taken from other apps are copied first, since permission to read them can end at any time. */
object Imports {
    private val counter = AtomicInteger()
    private fun folder(context: Context) = File(context.cacheDir, "work").apply { mkdirs() }

    fun newFile(context: Context, ending: String) = File(folder(context), "${System.currentTimeMillis()}-${counter.incrementAndGet()}$ending")

    /** Throws an IOException when the file can't be read. */
    fun copy(context: Context, uri: Uri, ending: String = ""): File {
        val file = newFile(context, ending)
        val input = try { context.contentResolver.openInputStream(uri) } catch (e: SecurityException) { throw java.io.IOException(e) }
        (input ?: throw java.io.IOException("No data")).use { from -> file.outputStream().use { from.copyTo(it) } }
        return file
    }

    fun name(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** Clears copies older than a day; newer ones may still be printing. */
    fun tidy(context: Context) {
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        for (name in listOf("work", "share", "camera", "copy")) File(context.cacheDir, name).listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }
}

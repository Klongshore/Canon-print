package io.github.klongshore.flipside.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.core.content.FileProvider
import io.github.klongshore.flipside.core.output.ScannedPage
import io.github.klongshore.flipside.core.scan.Corners
import io.github.klongshore.flipside.core.scan.PhotoOfPage
import io.github.klongshore.flipside.core.scan.Point
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.Imports
import io.github.klongshore.flipside.print.Picture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot

/** Takes a photo of a page with the camera app, straightens it and adds it to the scanned pages. */
@Composable
fun CameraScreen(back: () -> Unit, done: () -> Unit) {
    val context = LocalContext.current
    val runner = context.flipside.scanning
    val scope = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycleScope
    var path by rememberSaveable { mutableStateOf<String?>(null) }
    var photo by remember { mutableStateOf<Bitmap?>(null) }
    var corners by remember { mutableStateOf(Corners.WHOLE) }
    var whiten by rememberSaveable { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun load(file: File) = scope.launch {
        working = true
        val loaded = withContext(Dispatchers.IO) { runCatching { Picture.decode(file, 12e6).let { it to find(it) } }.getOrNull() }
        working = false
        if (loaded == null) problem = "The photo couldn't be opened." else { photo = loaded.first; corners = loaded.second ?: Corners.WHOLE; problem = null }
    }

    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> path?.let { if (ok) load(File(it)) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch { runCatching { withContext(Dispatchers.IO) { Imports.copy(context, uri) } }.onSuccess { path = it.path; load(it) }.onFailure { problem = "The photo couldn't be opened." } }
    }
    // Turning the device throws the photo out of memory, but the file is still there.
    LaunchedEffect(Unit) { path?.let { File(it) }?.takeIf { photo == null && it.length() > 0 }?.let { load(it) } }
    fun shoot() {
        val file = File(context.cacheDir, "camera").apply { mkdirs() }.let { File(it, "${System.currentTimeMillis()}.jpg") }
        path = file.path
        runCatching { take.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }.onFailure { problem = "There's no camera app on this device." }
    }

    val p = photo
    Page("Camera page", back, scroll = p == null, bottom = {
        if (p != null) BottomAction {
            OutlinedButton({ photo = null; path = null; shoot() }, enabled = !working) { Text("Retake") }
            Button({
                scope.launch {
                    working = true
                    val page = withContext(Dispatchers.Default) { runCatching { straighten(p, corners, whiten, runner.newPageFile()) }.getOrNull() }
                    working = false
                    if (page == null) problem = "The page couldn't be saved. Check the free space." else { runner.add(page); photo = null; path = null; done() }
                }
            }, enabled = !working) { Text(if (working) "Straightening" else "Use this page") }
        }
    }) {
        problem?.let { Panel(attention = true) { Text(it) } }
        if (p == null) {
            Note("Lay the page on something darker, hold the camera above it and take the photo. The app finds the corners and straightens the page. Then you can print it, or save it as a PDF.")
            if (working) CircularProgressIndicator()
            Button(::shoot) { Text("Take a photo") }
            OutlinedButton({ pick.launch("image/*") }) { Text("Use a photo I have") }
        } else {
            Note("Drag the dots onto the corners of the page.")
            Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CornerFrame(p, corners) { corners = it } }
            Toggle("Whiten the paper", whiten, note = "Evens out shadows. Turn it off for photos") { whiten = it }
        }
    }
}

private fun find(photo: Bitmap): Corners? {
    val w = 200
    val h = (200L * photo.height / photo.width).toInt().coerceIn(40, 600)
    val small = Bitmap.createScaledBitmap(photo, w, h, true)
    val pixels = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
    for (i in pixels.indices) pixels[i] = PhotoOfPage.luma(pixels[i])
    return PhotoOfPage.findCorners(pixels, w, h)
}

private fun straighten(photo: Bitmap, c: Corners, whiten: Boolean, to: File): ScannedPage {
    val (w, h) = c.size(photo.width, photo.height)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val from = c.list.flatMap { listOf((it.x * photo.width).toFloat(), (it.y * photo.height).toFloat()) }.toFloatArray()
    val matrix = Matrix().apply { setPolyToPoly(from, 0, floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat()), 0, 4) }
    android.graphics.Canvas(out).drawBitmap(photo, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    if (whiten) {
        val pixels = IntArray(w * h).also { out.getPixels(it, 0, w, 0, 0, w, h) }
        PhotoOfPage.whiten(pixels, w, h)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
    }
    to.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    out.recycle()
    // A photo has no real size, so take the page for a Letter sheet.
    return ScannedPage(to, w, h, 3, (maxOf(w, h) / 11).coerceIn(50, 1200))
}

@Composable
private fun CornerFrame(photo: Bitmap, corners: Corners, onChange: (Corners) -> Unit) {
    val current by rememberUpdatedState(corners)
    val image = remember(photo) { photo.asImageBitmap() }
    val accent = MaterialTheme.colorScheme.secondary
    Canvas(Modifier.aspectRatio(photo.width.toFloat() / photo.height).semantics { contentDescription = "Photo of the page with a dot on each corner" }.pointerInput(photo) {
        var held = 0
        detectDragGestures(onDragStart = { at -> held = current.list.indices.minBy { hypot(current.list[it].x * size.width - at.x, current.list[it].y * size.height - at.y) } }) { change, by ->
            change.consume()
            val moved = current.list.mapIndexed { i, q -> if (i != held) q else Point((q.x + by.x / size.width).coerceIn(0.0, 1.0), (q.y + by.y / size.height).coerceIn(0.0, 1.0)) }
            onChange(Corners(moved[0], moved[1], moved[2], moved[3]))
        }
    }) {
        drawImage(image, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
        val points = corners.list.map { Offset((it.x * size.width).toFloat(), (it.y * size.height).toFloat()) }
        drawPath(Path().apply { moveTo(points[0].x, points[0].y); points.drop(1).forEach { lineTo(it.x, it.y) }; close() }, accent, style = Stroke(3.dp.toPx()))
        for (o in points) { drawCircle(Color.White, 13.dp.toPx(), o); drawCircle(accent, 10.dp.toPx(), o) }
    }
}

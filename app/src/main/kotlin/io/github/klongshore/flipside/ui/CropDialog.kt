package io.github.klongshore.flipside.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.klongshore.flipside.core.output.Crop
import io.github.klongshore.flipside.print.Picture
import io.github.klongshore.flipside.scan.PageExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Turning a picture turns its crop with it. [Crop] is always in the file's own direction. */
internal fun Crop.shown(turns: Int): Crop = when (Math.floorMod(turns, 4)) {
    1 -> Crop(1 - bottom, left, 1 - top, right)
    2 -> Crop(1 - right, 1 - bottom, 1 - left, 1 - top)
    3 -> Crop(top, 1 - right, bottom, 1 - left)
    else -> this
}

internal fun Crop.stored(turns: Int): Crop = shown(4 - Math.floorMod(turns, 4))

/** Shows a whole picture with a frame to drag, a turn button and whatever else [actions] adds. */
@Composable
fun CropDialog(picture: Picture, title: String, onClose: () -> Unit, onChange: (Picture) -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    // Changes go in when the dialog closes, so that dragging doesn't redraw every preview.
    var crop by remember(picture.file, picture.turns, picture.crop) { mutableStateOf(picture.crop.shown(picture.turns)) }
    fun edited() = picture.copy(crop = crop.stored(picture.turns))
    val image by produceState<Bitmap?>(null, picture.file, picture.turns) {
        value = withContext(Dispatchers.IO) { runCatching { PageExport.render(picture.copy(crop = Crop()), 2e6) }.getOrNull() }
    }
    Dialog({ onChange(edited()); onClose() }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
                    TextButton({ onChange(edited()); onClose() }) { Text("Done") }
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(24.dp), contentAlignment = Alignment.Center) {
                    val b = image
                    if (b == null) CircularProgressIndicator() else CropFrame(b, crop) { crop = it }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton({ onChange(edited().copy(turns = (picture.turns + 1) % 4)) }) { Icon(Icons.AutoMirrored.Filled.RotateRight, "Turn right") }
                    TextButton({ crop = Crop() }, enabled = !crop.isWhole) { Text("Whole picture") }
                    actions()
                }
            }
        }
    }
}

@Composable
private fun CropFrame(bitmap: Bitmap, crop: Crop, onCrop: (Crop) -> Unit) {
    val current by rememberUpdatedState(crop)
    val reach = with(LocalDensity.current) { 36.dp.toPx() }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Canvas(
        Modifier.aspectRatio(bitmap.width.toFloat() / bitmap.height, matchHeightConstraintsFirst = false).semantics { contentDescription = "Drag the corners or edges to crop" }
            .pointerInput(bitmap) {
                var edges = BooleanArray(4)
                detectDragGestures(onDragStart = { at ->
                    val c = current
                    val near = floatArrayOf(abs(at.x - (c.left * size.width).toFloat()), abs(at.y - (c.top * size.height).toFloat()), abs(at.x - (c.right * size.width).toFloat()), abs(at.y - (c.bottom * size.height).toFloat()))
                    edges = BooleanArray(4) { near[it] < reach }
                    if (edges[0] && edges[2]) { if (near[0] < near[2]) edges[2] = false else edges[0] = false }
                    if (edges[1] && edges[3]) { if (near[1] < near[3]) edges[3] = false else edges[1] = false }
                }) { change, by ->
                    change.consume()
                    val c = current
                    val dx = by.x.toDouble() / size.width
                    val dy = by.y.toDouble() / size.height
                    if (edges.none { it }) {
                        val mx = dx.coerceIn(-c.left, 1 - c.right); val my = dy.coerceIn(-c.top, 1 - c.bottom)
                        onCrop(Crop(c.left + mx, c.top + my, c.right + mx, c.bottom + my))
                    } else onCrop(Crop(
                        if (edges[0]) (c.left + dx).coerceIn(0.0, c.right - 0.05) else c.left,
                        if (edges[1]) (c.top + dy).coerceIn(0.0, c.bottom - 0.05) else c.top,
                        if (edges[2]) (c.right + dx).coerceIn(c.left + 0.05, 1.0) else c.right,
                        if (edges[3]) (c.bottom + dy).coerceIn(c.top + 0.05, 1.0) else c.bottom,
                    ))
                }
            },
    ) {
        drawImage(image, dstOffset = IntOffset.Zero, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
        val r = Rect((crop.left * size.width).toFloat(), (crop.top * size.height).toFloat(), (crop.right * size.width).toFloat(), (crop.bottom * size.height).toFloat())
        val shade = Color.Black.copy(alpha = 0.5f)
        drawRect(shade, Offset.Zero, Size(size.width, r.top))
        drawRect(shade, Offset(0f, r.bottom), Size(size.width, size.height - r.bottom))
        drawRect(shade, Offset(0f, r.top), Size(r.left, r.height))
        drawRect(shade, Offset(r.right, r.top), Size(size.width - r.right, r.height))
        drawRect(Color.White, r.topLeft, r.size, style = Stroke(2.dp.toPx()))
        for (corner in listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight)) drawCircle(Color.White, 9.dp.toPx(), corner)
    }
}

package io.github.klongshore.flipside.print

import android.graphics.Bitmap
import android.graphics.Color
import io.github.klongshore.flipside.core.layout.Affine
import io.github.klongshore.flipside.core.layout.SidePlan
import io.github.klongshore.flipside.core.print.SideRaster
import io.github.klongshore.flipside.core.print.SideRenderer

/**
 * Draws sides strip by strip with Android's own graphics. With [halfDetail] every dot is drawn once
 * and sent four times, which is plenty for photos and makes the job a third of the size.
 */
class BitmapRenderer(private val source: PageSource, private val halfDetail: Boolean) : SideRenderer {
    override fun open(plan: SidePlan, color: Boolean): SideRaster = Strips(plan, color, if (halfDetail) 2 else 1)

    private inner class Strips(plan: SidePlan, private val color: Boolean, private val step: Int) : SideRaster {
        private val width = plan.width
        private val drawn = if (step == 1) plan else plan.scaled(1.0 / step)
        private var bitmap: Bitmap? = null
        private var pixels = IntArray(0)

        override fun read(top: Int, rows: Int, into: ByteArray) {
            val w = (width + step - 1) / step
            val h = (rows + step - 1) / step
            val b = bitmap?.takeIf { it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap?.recycle(); bitmap = it }
            b.eraseColor(Color.WHITE)
            for (cell in drawn.cells) if (cell.clip.bottom > top / step && cell.clip.top < top / step + h) source.draw(b, cell, 0, top / step)
            if (pixels.size < w * h) pixels = IntArray(w * h)
            b.getPixels(pixels, 0, w, 0, 0, w, h)
            var to = 0
            for (y in 0 until rows) {
                if (step == 2 && y % 2 == 1) {
                    val stride = width * if (color) 3 else 1
                    System.arraycopy(into, to - stride, into, to, stride)
                    to += stride
                    continue
                }
                val row = y / step * w
                if (color) for (x in 0 until width) {
                    val p = pixels[row + x / step]
                    into[to++] = (p shr 16).toByte(); into[to++] = (p shr 8).toByte(); into[to++] = p.toByte()
                } else for (x in 0 until width) {
                    val p = pixels[row + x / step]
                    into[to++] = ((((p shr 16) and 255) * 299 + ((p shr 8) and 255) * 587 + (p and 255) * 114 + 500) / 1000).toByte()
                }
            }
        }

        override fun close() { bitmap?.recycle(); bitmap = null }
    }

    companion object {
        fun SidePlan.scaled(s: Double) = SidePlan(
            Math.ceil(width * s).toInt(), Math.ceil(height * s).toInt(),
            cells.map { it.copy(transform = it.transform.then(Affine.scale(s)), clip = it.clip.map(Affine.scale(s))) },
        )

        /** One whole side as a small picture, for the preview. */
        fun preview(source: PageSource, plan: SidePlan, color: Boolean): Bitmap {
            val bitmap = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            plan.cells.forEach { source.draw(bitmap, it, 0, 0) }
            if (color) return bitmap
            val gray = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
            val paint = android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) }) }
            android.graphics.Canvas(gray).drawBitmap(bitmap, 0f, 0f, paint)
            bitmap.recycle()
            return gray
        }
    }
}

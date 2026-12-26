package io.github.klongshore.flipside.core.scan

import kotlin.math.abs
import kotlin.math.hypot

data class Point(val x: Double, val y: Double)

/** The corners of a page in a photo, as fractions of its width and height. */
data class Corners(val topLeft: Point, val topRight: Point, val bottomRight: Point, val bottomLeft: Point) {
    val list get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /** Width and height of the straightened page, for a photo of this many pixels. */
    fun size(width: Int, height: Int): Pair<Int, Int> {
        fun length(a: Point, b: Point) = hypot((a.x - b.x) * width, (a.y - b.y) * height)
        return maxOf(length(topLeft, topRight), length(bottomLeft, bottomRight)).toInt().coerceAtLeast(1) to
            maxOf(length(topLeft, bottomLeft), length(topRight, bottomRight)).toInt().coerceAtLeast(1)
    }

    companion object {
        val WHOLE = Corners(Point(0.02, 0.02), Point(0.98, 0.02), Point(0.98, 0.98), Point(0.02, 0.98))
    }
}

object PhotoOfPage {
    /**
     * Finds a light page on a darker table in a small gray picture (about 200 pixels across).
     * Returns null when nothing looks enough like a sheet of paper.
     */
    fun findCorners(gray: IntArray, width: Int, height: Int): Corners? {
        val threshold = split(gray)
        val seen = BooleanArray(gray.size)
        val queue = IntArray(gray.size)
        var best = IntArray(0)
        for (start in gray.indices) {
            if (seen[start] || gray[start] < threshold) continue
            var head = 0
            var tail = 0
            queue[tail++] = start; seen[start] = true
            while (head < tail) {
                val p = queue[head++]
                val x = p % width
                fun visit(q: Int) { if (!seen[q] && gray[q] >= threshold) { seen[q] = true; queue[tail++] = q } }
                if (x > 0) visit(p - 1)
                if (x < width - 1) visit(p + 1)
                if (p >= width) visit(p - width)
                if (p < gray.size - width) visit(p + width)
            }
            if (tail > best.size) best = queue.copyOf(tail)
        }
        if (best.size < gray.size * 0.12) return null
        fun corner(score: (Int, Int) -> Int): Point = best.maxBy { score(it % width, it / width) }.let { Point((it % width + 0.5) / width, (it / width + 0.5) / height) }
        val c = Corners(corner { x, y -> -x - y }, corner { x, y -> x - y }, corner { x, y -> x + y }, corner { x, y -> y - x })
        // A sheet fills its own four corners. A lamp's reflection or a round plate doesn't.
        val area = c.list.indices.sumOf { i -> val a = c.list[i]; val b = c.list[(i + 1) % 4]; a.x * b.y - b.x * a.y }.let { abs(it) / 2 } * gray.size
        return c.takeIf { best.size > area * 0.6 && area > gray.size * 0.12 && best.size < area * 1.3 }
    }

    /** The brightness that best separates two groups of pixels (Otsu's method). */
    private fun split(gray: IntArray): Int {
        val counts = IntArray(256)
        gray.forEach { counts[it.coerceIn(0, 255)]++ }
        val total = gray.sumOf { it.toLong() }.toDouble()
        var below = 0
        var sumBelow = 0.0
        var best = 128
        var bestScore = -1.0
        for (t in 0 until 255) {
            below += counts[t]; sumBelow += t.toDouble() * counts[t]
            val above = gray.size - below
            if (below == 0 || above == 0) continue
            val d = sumBelow / below - (total - sumBelow) / above
            val score = below.toDouble() * above * d * d
            if (score > bestScore) { bestScore = score; best = t + 1 }
        }
        return best
    }

    /**
     * Evens out shadows on a photographed page and makes the paper white. [pixels] are 0xAARRGGBB
     * and are changed in place.
     */
    fun whiten(pixels: IntArray, width: Int, height: Int) {
        val block = maxOf(16, maxOf(width, height) / 48)
        val columns = (width + block - 1) / block
        val rows = (height + block - 1) / block
        val paper = FloatArray(columns * rows)
        val counts = IntArray(256)
        for (r in 0 until rows) for (c in 0 until columns) {
            counts.fill(0)
            var n = 0
            var y = r * block
            while (y < minOf(height, (r + 1) * block)) {
                var x = c * block
                while (x < minOf(width, (c + 1) * block)) { counts[luma(pixels[y * width + x])]++; n++; x += 2 }
                y += 2
            }
            var left = n / 10
            var v = 255
            while (v > 0 && left >= counts[v]) { left -= counts[v]; v-- }
            paper[r * columns + c] = v.toFloat()
        }
        // A dark block is a picture or thick print rather than shadow, so it borrows from its neighbours.
        val typical = paper.sorted()[paper.size * 3 / 4]
        for (i in paper.indices) paper[i] = maxOf(paper[i], typical * 0.45f)
        for (y in 0 until height) {
            val fy = ((y + 0.5f) / block - 0.5f).coerceIn(0f, rows - 1f)
            val r0 = fy.toInt(); val r1 = minOf(r0 + 1, rows - 1); val ty = fy - r0
            for (x in 0 until width) {
                val fx = ((x + 0.5f) / block - 0.5f).coerceIn(0f, columns - 1f)
                val c0 = fx.toInt(); val c1 = minOf(c0 + 1, columns - 1); val tx = fx - c0
                val top = paper[r0 * columns + c0] * (1 - tx) + paper[r0 * columns + c1] * tx
                val bottom = paper[r1 * columns + c0] * (1 - tx) + paper[r1 * columns + c1] * tx
                val gain = 265f / (top * (1 - ty) + bottom * ty).coerceAtLeast(40f)
                val p = pixels[y * width + x]
                fun lift(v: Int) = (v * gain).toInt().coerceAtMost(255)
                pixels[y * width + x] = (p and -0x1000000) or (lift((p shr 16) and 255) shl 16) or (lift((p shr 8) and 255) shl 8) or lift(p and 255)
            }
        }
    }

    fun luma(p: Int) = (((p shr 16) and 255) * 299 + ((p shr 8) and 255) * 587 + (p and 255) * 114) / 1000
}

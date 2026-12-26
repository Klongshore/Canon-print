package io.github.klongshore.flipside.core.layout

import kotlin.math.roundToInt

/** Maps x, y to (a*x + c*y + tx, b*x + d*y + ty). */
data class Affine(val a: Double, val b: Double, val c: Double, val d: Double, val tx: Double, val ty: Double) {
    /** This transform first, then [next]. */
    fun then(next: Affine) = Affine(
        next.a * a + next.c * b, next.b * a + next.d * b,
        next.a * c + next.c * d, next.b * c + next.d * d,
        next.a * tx + next.c * ty + next.tx, next.b * tx + next.d * ty + next.ty,
    )

    fun map(x: Double, y: Double) = (a * x + c * y + tx) to (b * x + d * y + ty)

    companion object {
        val IDENTITY = Affine(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        fun scale(s: Double) = Affine(s, 0.0, 0.0, s, 0.0, 0.0)
        fun translate(x: Double, y: Double) = Affine(1.0, 0.0, 0.0, 1.0, x, y)

        /** Half a turn within a [width] by [height] page. */
        fun halfTurn(width: Double, height: Double) = Affine(-1.0, 0.0, 0.0, -1.0, width, height)
    }
}

data class Box(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top
    fun map(t: Affine): Box {
        val (x1, y1) = t.map(left, top)
        val (x2, y2) = t.map(right, bottom)
        return Box(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
    }
}

/** Width and height of a page or picture in its own units. [unitsPerInch] is 0 when it has no real size. */
data class SourceSize(val width: Double, val height: Double, val unitsPerInch: Double = 0.0)

/** One page or picture on a side: where it goes, and the area it must stay inside. */
data class Cell(val source: Int, val transform: Affine, val clip: Box)

/** One side of a sheet, in printer pixels of the whole sheet. */
data class SidePlan(val width: Int, val height: Int, val cells: List<Cell>) {
    fun turned() = Affine.halfTurn(width.toDouble(), height.toDouble()).let { turn ->
        copy(cells = cells.map { it.copy(transform = it.transform.then(turn), clip = it.clip.map(turn)) })
    }
}

object Placement {
    fun pixels(hundredthsMm: Int, dpi: Int): Int = (hundredthsMm * dpi / 2540.0).roundToInt()

    /** Lays every source page out, [PrintSettings.pagesPerSide] to a side. */
    fun sides(sources: List<SourceSize>, settings: PrintSettings, dpi: Int): List<SidePlan> {
        val perSide = settings.pagesPerSide.coerceAtLeast(1)
        return sources.indices.chunked(perSide).map { side(it, sources, settings, dpi) }
    }

    private fun side(pages: List<Int>, sources: List<SourceSize>, settings: PrintSettings, dpi: Int): SidePlan {
        val width = pixels(settings.paper.width, dpi)
        val height = pixels(settings.paper.height, dpi)
        val m = settings.paper.marginsFor(settings.borderless, settings.duplex)
        val area = Box(
            pixels(m.left, dpi).toDouble(), pixels(m.top, dpi).toDouble(),
            (width - pixels(m.right, dpi)).toDouble(), (height - pixels(m.bottom, dpi)).toDouble(),
        )
        val boxes = if (settings.pagesPerSide <= 1) listOf(area) else split(area, settings.pagesPerSide, sources[pages[0]], dpi)
        return SidePlan(width, height, pages.mapIndexed { i, page ->
            place(page, sources[page], boxes[i], settings, dpi, width, height)
        })
    }

    /**
     * Divides [area] for several pages. Two tall pages share a side by lying sideways, so they
     * read left to right once the sheet is turned; that puts the first of them at the bottom.
     */
    private fun split(area: Box, count: Int, first: SourceSize, dpi: Int): List<Box> {
        val gap = pixels(400, dpi) / 2.0
        val midY = (area.top + area.bottom) / 2
        val midX = (area.left + area.right) / 2
        val top = area.copy(bottom = midY - gap)
        val bottom = area.copy(top = midY + gap)
        if (count == 2) return if (first.width <= first.height) listOf(bottom, top) else listOf(top, bottom)
        val quarters = listOf(top.copy(right = midX - gap), top.copy(left = midX + gap), bottom.copy(right = midX - gap), bottom.copy(left = midX + gap))
        // Wide pages lie sideways here too: bottom left, top left, bottom right, top right.
        return if (first.width <= first.height) quarters else listOf(quarters[2], quarters[0], quarters[3], quarters[1])
    }

    private fun place(index: Int, source: SourceSize, box: Box, settings: PrintSettings, dpi: Int, width: Int, height: Int): Cell {
        val sideways = (source.width > source.height) != (box.width > box.height) && source.width != source.height
        // A quarter turn to the left: the top of the page ends up along the left edge of the sheet.
        val turn = if (sideways) Affine(0.0, -1.0, 1.0, 0.0, 0.0, source.width) else Affine.IDENTITY
        val w = if (sideways) source.height else source.width
        val h = if (sideways) source.width else source.height
        val natural = if (source.unitsPerInch > 0) dpi / source.unitsPerInch else 0.0
        val fit = minOf(box.width / w, box.height / h)
        val base = when (settings.scaling) {
            Scaling.FIT -> fit
            Scaling.FILL -> maxOf(box.width / w, box.height / h)
            Scaling.ACTUAL -> if (natural > 0) natural else fit
        }
        val scale = base * settings.scalePercent / 100.0
        // A page at its real size lines up with the sheet, not with the printable part of it.
        val whole = settings.scaling == Scaling.ACTUAL && settings.pagesPerSide <= 1
        val into = if (whole) Box(0.0, 0.0, width.toDouble(), height.toDouble()) else box
        val x = into.left + (into.width - w * scale) / 2
        val y = into.top + (into.height - h * scale) / 2
        return Cell(index, turn.then(Affine.scale(scale)).then(Affine.translate(x, y)), box)
    }
}

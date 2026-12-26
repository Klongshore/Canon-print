package io.github.klongshore.flipside.core.layout

/** One sheet of paper. The numbers are sides of the document from 0; null is a blank side. */
data class Sheet(val front: Int?, val back: Int?)

object SheetPlanner {
    /** Pairs [sides] into sheets and repeats the whole set for each copy, so copies come out collated. */
    fun plan(sides: Int, duplex: Boolean, copies: Int = 1): List<Sheet> {
        require(sides >= 0 && copies >= 1)
        val one = if (duplex) (0 until sides step 2).map { Sheet(it, (it + 1).takeIf { b -> b < sides }) }
        else (0 until sides).map { Sheet(it, null) }
        return List(copies) { one }.flatten()
    }

    /** Splits between sheets, never between the two sides of one. [pagesPerJob] of 0 means one job. */
    fun batches(sheets: List<Sheet>, duplex: Boolean, pagesPerJob: Int): List<List<Sheet>> {
        if (sheets.isEmpty()) return emptyList()
        if (pagesPerJob <= 0) return listOf(sheets)
        return sheets.chunked(maxOf(1, if (duplex) pagesPerJob / 2 else pagesPerJob))
    }
}

/**
 * Two-sided printing without the printer's help: all the fronts, then the same stack again for the
 * backs. The MX920 delivers paper printed side up and feeds the top sheet of the cassette first, so
 * with the fronts printed last to first the stack goes back in exactly as it came out.
 */
object GuidedFlip {
    fun fronts(sheets: List<Sheet>, lastFirst: Boolean = true): List<Sheet> =
        sheets.map { Sheet(it.front, null) }.let { if (lastFirst) it.reversed() else it }

    /** A sheet without a back still goes through, so that the rest of the stack stays in step. */
    fun backs(sheets: List<Sheet>): List<Sheet> = sheets.map { Sheet(it.back, null) }

    /**
     * Whether to turn the backs by 180 degrees. The edge that led on the first pass trails on the
     * second, so a page bound on the long edge has to be turned to end up the same way up.
     */
    fun turnsBack(duplex: Duplex, opposite: Boolean = false): Boolean = (duplex == Duplex.LONG_EDGE) != opposite
}

object PageRange {
    /**
     * Reads "1-3, 5, 8-" into page indexes from 0. Returns null when the text makes no sense or
     * names a page that isn't there. Blank text means every page.
     */
    fun parse(text: String, pageCount: Int): List<Int>? {
        if (text.isBlank()) return (0 until pageCount).toList()
        val pages = mutableListOf<Int>()
        for (part in text.split(',')) {
            val piece = part.trim()
            if (piece.isEmpty()) return null
            val match = Regex("""(\d{0,6})\s*(-)?\s*(\d{0,6})""").matchEntire(piece) ?: return null
            val (from, dash, to) = match.destructured
            if (from.isEmpty() && to.isEmpty()) return null
            val first = if (from.isEmpty()) 1 else from.toInt()
            val last = if (dash.isEmpty()) first else if (to.isEmpty()) pageCount else to.toInt()
            if (first < 1 || last > pageCount || first > last) return null
            pages += (first..last).map { it - 1 }
        }
        return pages
    }
}

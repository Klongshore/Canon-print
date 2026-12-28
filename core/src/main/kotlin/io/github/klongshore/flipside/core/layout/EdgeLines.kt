package io.github.klongshore.flipside.core.layout

/** The lines near the edge of the test sheet, in points (72 to an inch). */
object EdgeLines {
    const val STROKE = 0.6
    private const val POINTS_PER_HMM = 72 / 2540.0

    /**
     * The middle of each line, from the outside in. The first runs along the edge of what the printer can
     * reach, a tenth of a millimetre inside so none of it is trimmed; the others are 10 and 15 mm in.
     */
    fun of(paper: PaperSize, duplex: Duplex): List<Box> {
        val w = paper.width * POINTS_PER_HMM
        val h = paper.height * POINTS_PER_HMM
        val m = paper.marginsFor(false, duplex)
        val inside = 10 * POINTS_PER_HMM + STROKE / 2
        val reach = Box(
            m.left * POINTS_PER_HMM + inside, m.top * POINTS_PER_HMM + inside,
            w - m.right * POINTS_PER_HMM - inside, h - m.bottom * POINTS_PER_HMM - inside,
        )
        return listOf(reach) + listOf(1000, 1500).map { val d = it * POINTS_PER_HMM; Box(d, d, w - d, h - d) }
    }
}

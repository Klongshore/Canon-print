package io.github.klongshore.flipside.core.scan

import io.github.klongshore.flipside.core.layout.Duplex

enum class ScanSource(val label: String) {
    GLASS("Glass"), FEEDER("Feeder, one side"), FEEDER_BOTH_SIDES("Feeder, both sides");
    val isFeeder get() = this != GLASS
}

enum class ScanColor(val label: String) { COLOR("Color"), GRAY("Gray"), BLACK_WHITE("Black and white") }

/** Sizes in hundredths of a millimetre. The glass ends at A4; Legal goes through the feeder. */
enum class ScanSize(val label: String, val width: Int, val height: Int, val feeder: Boolean, val glass: Boolean, val bothSides: Boolean) {
    LETTER("Letter", 21590, 27940, true, true, true),
    A4("A4", 21000, 29700, true, true, true),
    LEGAL("Legal", 21590, 35560, true, false, false),
    A5("A5", 14800, 21000, true, true, false),
    B5("B5", 18200, 25700, true, true, false),
    PHOTO_4X6("4 x 6 in", 10160, 15240, false, true, false),
    PHOTO_5X7("5 x 7 in", 12700, 17780, false, true, false),
    PHOTO_8X10("8 x 10 in", 20320, 25400, false, true, false),
    CARD("Card", 9100, 5500, false, true, false),
    SQUARE("5 x 5 in", 12700, 12700, false, true, false),
    WHOLE_GLASS("Whole glass", 21600, 29690, false, true, false);

    fun fits(source: ScanSource) = when (source) {
        ScanSource.GLASS -> glass
        ScanSource.FEEDER -> feeder
        ScanSource.FEEDER_BOTH_SIDES -> bothSides
    }
}

data class ScanSettings(
    val source: ScanSource = ScanSource.GLASS,
    val size: ScanSize = ScanSize.LETTER,
    val dpi: Int = 300,
    val color: ScanColor = ScanColor.COLOR,
    /** How the two sides of the original are bound; backs of long-edge pages arrive upside down. */
    val binding: Duplex = Duplex.LONG_EDGE,
) {
    fun checked(): ScanSettings {
        var s = this
        if (!s.size.fits(s.source)) s = s.copy(size = ScanSize.LETTER)
        val allowed = resolutions(s.source, s.size)
        if (s.dpi !in allowed) s = s.copy(dpi = allowed.minBy { kotlin.math.abs(it - s.dpi) })
        return s
    }

    companion object {
        /** The largest pages stop at 1200 dpi, because a page at 2400 would take 1.6 GB. */
        fun resolutions(source: ScanSource, size: ScanSize): List<Int> = when {
            source.isFeeder -> listOf(75, 150, 300, 600)
            size.width.toLong() * size.height <= 12700L * 17780 -> listOf(75, 150, 300, 600, 1200, 2400)
            else -> listOf(75, 150, 300, 600, 1200)
        }
    }
}

/** Receives the pages of a scan as they come off the scanner. */
interface ScanSink {
    /** A page is starting. [rows] is what was asked for; a short sheet can end earlier. */
    fun startPage(index: Int, width: Int, rows: Int, channels: Int)
    /** One row, top first. The array is reused for the next one. */
    fun row(data: ByteArray)
    /** The page ended after [rows] rows. [upsideDown] says it still has to be turned by 180 degrees. */
    fun endPage(rows: Int, upsideDown: Boolean)
}

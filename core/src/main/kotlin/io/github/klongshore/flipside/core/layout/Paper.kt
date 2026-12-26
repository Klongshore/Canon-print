package io.github.klongshore.flipside.core.layout

/** Which way the back of a sheet is turned over. */
enum class Duplex { OFF, LONG_EDGE, SHORT_EDGE }

enum class Cassette { UPPER, LOWER }

/** Edges the printer can't reach, in hundredths of a millimetre. */
data class Margins(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object { val NONE = Margins(0, 0, 0, 0) }
}

/**
 * The paper sizes Canon documents for the MX920 series. Measurements are in hundredths of a
 * millimetre; the cassette, borderless and two-sided columns come from the printer's own manual.
 */
enum class PaperSize(
    val label: String,
    val ippName: String,
    val width: Int,
    val height: Int,
    val cassette: Cassette,
    val borderless: Boolean,
    val duplex: Boolean,
    val margins: Margins,
) {
    LETTER("Letter 8.5 x 11 in", "na_letter_8.5x11in", 21590, 27940, Cassette.LOWER, true, true, Margins(640, 300, 630, 500)),
    LEGAL("Legal 8.5 x 14 in", "na_legal_8.5x14in", 21590, 35560, Cassette.LOWER, false, false, Margins(640, 300, 630, 500)),
    A4("A4 210 x 297 mm", "iso_a4_210x297mm", 21000, 29700, Cassette.LOWER, true, true, Margins(340, 300, 340, 500)),
    A5("A5 148 x 210 mm", "iso_a5_148x210mm", 14800, 21000, Cassette.LOWER, false, true, Margins(340, 300, 340, 500)),
    B5("B5 182 x 257 mm", "jis_b5_182x257mm", 18200, 25700, Cassette.LOWER, false, true, Margins(340, 300, 340, 500)),
    PHOTO_4X6("4 x 6 in", "na_index-4x6_4x6in", 10160, 15240, Cassette.UPPER, true, false, Margins(340, 300, 340, 500)),
    PHOTO_5X7("5 x 7 in", "na_5x7_5x7in", 12700, 17780, Cassette.UPPER, true, false, Margins(340, 300, 340, 500)),
    PHOTO_8X10("8 x 10 in", "na_govt-letter_8x10in", 20320, 25400, Cassette.LOWER, true, false, Margins(340, 300, 340, 500)),
    ENVELOPE_10("Envelope #10", "na_number-10_4.125x9.5in", 10477, 24130, Cassette.LOWER, false, false, Margins(560, 300, 560, 3740)),
    ENVELOPE_DL("Envelope DL", "iso_dl_110x220mm", 11000, 22000, Cassette.LOWER, false, false, Margins(560, 300, 560, 3740));

    val isEnvelope get() = this == ENVELOPE_10 || this == ENVELOPE_DL

    fun marginsFor(borderless: Boolean, duplex: Duplex): Margins = when {
        borderless && this.borderless -> Margins.NONE
        // The printer gives up another 2 mm at the top when it turns the sheet over itself.
        duplex != Duplex.OFF -> margins.copy(top = margins.top + 200)
        else -> margins
    }

    companion object {
        /** The size nearest to the given one, or null when nothing is within 3 mm. Either orientation matches. */
        fun closestTo(widthHmm: Int, heightHmm: Int): PaperSize? {
            val w = minOf(widthHmm, heightHmm)
            val h = maxOf(widthHmm, heightHmm)
            return entries.minBy { maxOf(kotlin.math.abs(it.width - w), kotlin.math.abs(it.height - h)) }
                .takeIf { kotlin.math.abs(it.width - w) <= 300 && kotlin.math.abs(it.height - h) <= 300 }
        }
    }
}

/**
 * Paper types the MX920 series documents. [ippNames] are tried in order against what the printer
 * lists; [urfCode] is the matching number in the page header.
 */
enum class PaperType(
    val label: String,
    val ippNames: List<String>,
    val urfCode: Int,
    val upperCassette: Boolean,
    val borderless: Boolean,
    val sizes: Set<PaperSize>,
) {
    PLAIN("Plain paper", listOf("stationery"), 1, false, false,
        setOf(PaperSize.LETTER, PaperSize.LEGAL, PaperSize.A4, PaperSize.A5, PaperSize.B5)),
    PLUS_GLOSSY_II("Photo Paper Plus Glossy II", listOf("photographic-glossy", "photographic"), 11, true, true,
        setOf(PaperSize.PHOTO_4X6, PaperSize.PHOTO_5X7, PaperSize.LETTER, PaperSize.A4, PaperSize.PHOTO_8X10)),
    PRO_PLATINUM("Photo Paper Pro Platinum", listOf("photographic-high-gloss", "photographic-glossy", "photographic"), 12, true, true,
        setOf(PaperSize.PHOTO_4X6, PaperSize.LETTER, PaperSize.A4, PaperSize.PHOTO_8X10)),
    GLOSSY("Photo Paper Glossy", listOf("photographic-glossy", "photographic"), 11, true, true,
        setOf(PaperSize.PHOTO_4X6, PaperSize.LETTER, PaperSize.A4)),
    SEMI_GLOSS("Photo Paper Plus Semi-gloss", listOf("photographic-semi-gloss", "photographic-satin", "photographic-glossy", "photographic"), 10, true, true,
        setOf(PaperSize.PHOTO_4X6, PaperSize.PHOTO_5X7, PaperSize.LETTER, PaperSize.A4, PaperSize.PHOTO_8X10)),
    LUSTER("Photo Paper Pro Luster", listOf("photographic-satin", "photographic-semi-gloss", "photographic-glossy", "photographic"), 9, false, true,
        setOf(PaperSize.LETTER, PaperSize.A4)),
    MATTE("Matte Photo Paper", listOf("photographic-matte", "photographic"), 8, true, true,
        setOf(PaperSize.PHOTO_4X6, PaperSize.LETTER, PaperSize.A4)),
    HIGH_RESOLUTION("High Resolution Paper", listOf("stationery-inkjet", "stationery-coated", "photographic-matte", "stationery"), 13, false, false,
        setOf(PaperSize.LETTER, PaperSize.A4)),
    T_SHIRT("T-Shirt Transfers", listOf("transfer", "other", "stationery"), 13, false, false,
        setOf(PaperSize.LETTER, PaperSize.A4)),
    ENVELOPE("Envelope", listOf("envelope"), 3, false, false,
        setOf(PaperSize.ENVELOPE_10, PaperSize.ENVELOPE_DL));

    val isPhoto get() = ippNames.last() == "photographic"
}

enum class Quality(val label: String, val ipp: Int) { DRAFT("Fast", 3), STANDARD("Standard", 4), HIGH("High", 5) }

/** How a picture or page sits in the space it gets. */
enum class Scaling { FIT, FILL, ACTUAL }

/**
 * Everything chosen for one print. [checked] applies the printer's rules, so nothing further down
 * has to wonder whether a combination makes sense.
 */
data class PrintSettings(
    val paper: PaperSize = PaperSize.LETTER,
    val type: PaperType = PaperType.PLAIN,
    val duplex: Duplex = Duplex.OFF,
    val color: Boolean = true,
    val quality: Quality = Quality.STANDARD,
    val copies: Int = 1,
    val borderless: Boolean = false,
    val scaling: Scaling = Scaling.FIT,
    val scalePercent: Int = 100,
    val pagesPerSide: Int = 1,
    val guidedFlip: Boolean = false,
) {
    val canDuplex get() = type == PaperType.PLAIN && paper.duplex
    val canBorderless get() = type.borderless && paper.borderless && duplex == Duplex.OFF
    val cassette get() = paper.cassette

    /** The nearest settings the printer accepts, and a sentence for each thing that had to change. */
    fun checked(): Pair<PrintSettings, List<String>> {
        val notes = mutableListOf<String>()
        var s = this
        if (s.paper !in s.type.sizes) {
            val type = PaperType.entries.first { s.paper in it.sizes }
            notes += "${s.type.label} doesn't come in ${s.paper.label}, so the paper type is now ${type.label}."
            s = s.copy(type = type)
        }
        if (s.duplex != Duplex.OFF && !s.canDuplex) {
            notes += if (s.type != PaperType.PLAIN) "Double-sided is for plain paper only, so this prints on one side."
            else "The printer can't turn ${s.paper.label} over, so this prints on one side."
            s = s.copy(duplex = Duplex.OFF)
        }
        if (s.borderless && !s.canBorderless) {
            notes += "Borderless needs photo paper and one-sided printing, so this prints with borders."
            s = s.copy(borderless = false)
        }
        if (s.quality == Quality.DRAFT && s.type != PaperType.PLAIN) s = s.copy(quality = Quality.STANDARD)
        s = s.copy(copies = s.copies.coerceIn(1, 99), scalePercent = s.scalePercent.coerceIn(25, 400))
        return s to notes
    }
}

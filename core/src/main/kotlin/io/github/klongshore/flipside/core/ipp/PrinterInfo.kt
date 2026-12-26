package io.github.klongshore.flipside.core.ipp

import io.github.klongshore.flipside.core.layout.Duplex

/** How the printer wants the picture for the back of a sheet when it turns the paper over itself. */
enum class SheetBack { NORMAL, ROTATED, FLIPPED, MANUAL_TUMBLE }

data class Marker(val name: String, val level: Int?, val color: String?)

/** What the printer says about itself, read from its answer to "Get-Printer-Attributes". */
class PrinterInfo(private val attributes: Map<String, IppAttribute>) {
    constructor(answer: IppMessage) : this(
        answer.groups.filter { it.tag == Tag.PRINTER }.flatMap { it.attributes }.associateBy { it.name },
    )

    operator fun get(name: String): IppAttribute? = attributes[name]
    private fun strings(name: String): List<String> = attributes[name]?.strings.orEmpty()
    private fun ints(name: String): List<Int> = attributes[name]?.ints.orEmpty()

    val name: String get() = strings("printer-info").firstOrNull()?.ifBlank { null } ?: strings("printer-name").firstOrNull().orEmpty()
    val model: String get() = strings("printer-make-and-model").firstOrNull().orEmpty()
    val formats: List<String> get() = strings("document-format-supported")
    val urf: List<String> get() = strings("urf-supported").flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
    val sides: List<String> get() = strings("sides-supported")
    val media: List<String> get() = strings("media-supported")
    val mediaTypes: List<String> get() = strings("media-type-supported")
    val mediaSources: List<String> get() = strings("media-source-supported")
    val reasons: List<String> get() = strings("printer-state-reasons").filter { it != "none" }
    val stateMessage: String get() = strings("printer-state-message").firstOrNull().orEmpty()
    val state: PrinterState get() = when (ints("printer-state").firstOrNull()) {
        3 -> PrinterState.IDLE
        4 -> PrinterState.PRINTING
        5 -> PrinterState.STOPPED
        else -> PrinterState.UNKNOWN
    }
    val accepting: Boolean get() = attributes["printer-is-accepting-jobs"]?.values?.firstOrNull() as? Boolean ?: true

    val takesUrf: Boolean get() = "image/urf" in formats || urf.isNotEmpty()
    val takesJpeg: Boolean get() = "image/jpeg" in formats
    val saysDuplex: Boolean get() = sides.any { it.startsWith("two-sided") } || urf.any { it.startsWith("DM") }
    val color: Boolean get() = attributes["color-supported"]?.values?.firstOrNull() as? Boolean
        ?: urf.isEmpty().or(urf.any { it.startsWith("SRGB") || it.startsWith("DEVRGB") })
    val adminUrl: String? get() = strings("printer-more-info").firstOrNull()

    /** Dots per inch to draw at: 600 when listed, or else the largest one that is. */
    val dpi: Int get() {
        val listed = urf.firstOrNull { it.startsWith("RS") }?.drop(2)?.split('-')?.mapNotNull { it.toIntOrNull() }.orEmpty()
        return if (listed.isEmpty() || 600 in listed) 600 else listed.max()
    }

    val qualities: List<Int> get() = (urf.firstOrNull { it.startsWith("PQ") }?.drop(2)?.split('-')?.mapNotNull { it.toIntOrNull() }
        ?.let { if (it.size == 2) (it[0]..it[1]).toList() else it } ?: ints("print-quality-supported")).ifEmpty { listOf(4) }

    private val inputSlots: List<Int> get() = urf.firstOrNull { it.startsWith("IS") }?.drop(2)?.split('-')?.mapNotNull { it.toIntOrNull() }.orEmpty()

    /** The number to put in the page header for this cassette, or 0 to leave it to the printer. */
    fun inputSlot(upper: Boolean): Int = (if (upper) 11 else 13).takeIf { it in inputSlots } ?: 0

    fun mediaSource(upper: Boolean): String? =
        (if (upper) listOf("top", "photo", "tray-1", "upper") else listOf("bottom", "main", "tray-2", "lower")).firstOrNull { it in mediaSources }

    fun mediaType(candidates: List<String>): String? =
        if (mediaTypes.isEmpty()) candidates.last() else candidates.firstOrNull { it in mediaTypes }

    val sheetBack: SheetBack get() {
        urf.firstOrNull { it.length == 3 && it.startsWith("DM") }?.let {
            when (it) {
                "DM1" -> return SheetBack.NORMAL
                "DM2" -> return SheetBack.FLIPPED
                "DM3" -> return SheetBack.ROTATED
                "DM4" -> return SheetBack.MANUAL_TUMBLE
            }
        }
        return when (strings("pwg-raster-document-sheet-back").firstOrNull()) {
            "normal" -> SheetBack.NORMAL
            "flipped" -> SheetBack.FLIPPED
            "manual-tumble" -> SheetBack.MANUAL_TUMBLE
            else -> SheetBack.ROTATED // what an MX920 has been seen to list
        }
    }

    val markers: List<Marker> get() {
        val names = strings("marker-names")
        val levels = ints("marker-levels")
        val colors = strings("marker-colors")
        return names.mapIndexed { i, n -> Marker(n, levels.getOrNull(i)?.takeIf { it in 0..100 }, colors.getOrNull(i)) }
    }

    /** Everything the printer said, one attribute to a line. */
    fun asText(): String = attributes.values.sortedBy { it.name }.joinToString("\n") { "${it.name} = ${it.strings.joinToString(", ")}" }

    companion object {
        /** Whether to turn the back of a sheet by 180 degrees before sending it. */
        fun turnsBack(back: SheetBack, duplex: Duplex): Boolean = when (back) {
            SheetBack.ROTATED -> duplex == Duplex.LONG_EDGE
            SheetBack.MANUAL_TUMBLE -> duplex == Duplex.SHORT_EDGE
            else -> false
        }
    }
}

enum class PrinterState { IDLE, PRINTING, STOPPED, UNKNOWN }

enum class JobState(val code: Int) {
    PENDING(3), HELD(4), PROCESSING(5), STOPPED(6), CANCELED(7), ABORTED(8), COMPLETED(9), UNKNOWN(-1);

    val isOver get() = this == CANCELED || this == ABORTED || this == COMPLETED

    companion object { fun of(code: Int?) = entries.firstOrNull { it.code == code } ?: UNKNOWN }
}

data class JobStatus(val id: Int, val state: JobState, val reasons: List<String> = emptyList(), val sheetsDone: Int? = null)

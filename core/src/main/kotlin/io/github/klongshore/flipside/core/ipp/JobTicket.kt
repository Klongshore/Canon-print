package io.github.klongshore.flipside.core.ipp

import io.github.klongshore.flipside.core.layout.Cassette
import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.layout.PrintSettings

/** The name, format and settings that go with a job. */
data class JobTicket(val name: String, val format: String, val attributes: List<IppAttribute>) {
    companion object {
        /**
         * Asks for the settings in the printer's own words, leaving out whatever it doesn't list.
         * With [plain] only the essentials go in, for a printer that turned the full set down.
         */
        fun of(name: String, format: String, settings: PrintSettings, printer: PrinterInfo, chooseCassette: Boolean = true, plain: Boolean = false): JobTicket {
            val attributes = mutableListOf<IppAttribute>()
            if (settings.duplex != Duplex.OFF || printer.sides.isNotEmpty()) attributes += IppAttribute("sides", Tag.KEYWORD, when (settings.duplex) {
                Duplex.OFF -> "one-sided"
                Duplex.LONG_EDGE -> "two-sided-long-edge"
                Duplex.SHORT_EDGE -> "two-sided-short-edge"
            })
            val takesCollection = printer["media-col-supported"] != null
            if (plain || !takesCollection) {
                attributes += IppAttribute("media", Tag.KEYWORD, settings.paper.ippName)
            } else {
                attributes += mediaCollection(settings, printer, chooseCassette)
            }
            if (!plain) {
                if (printer["print-quality-supported"] != null || printer.urf.any { it.startsWith("PQ") }) {
                    val quality = if (settings.quality.ipp in printer.qualities) settings.quality.ipp else 4
                    attributes += IppAttribute("print-quality", Tag.ENUM, quality)
                }
                val modes = printer["print-color-mode-supported"]?.strings.orEmpty()
                val mode = if (settings.color) "color" else "monochrome"
                if (mode in modes) attributes += IppAttribute("print-color-mode", Tag.KEYWORD, mode)
            }
            return JobTicket(name, format, attributes)
        }

        private fun mediaCollection(settings: PrintSettings, printer: PrinterInfo, chooseCassette: Boolean): IppAttribute {
            val listed = printer["media-col-supported"]?.strings.orEmpty()
            val members = mutableListOf(IppAttribute.collection("media-size",
                IppAttribute("x-dimension", Tag.INTEGER, settings.paper.width),
                IppAttribute("y-dimension", Tag.INTEGER, settings.paper.height),
            ))
            if ("media-type" in listed) printer.mediaType(settings.type.ippNames)?.let { members += IppAttribute("media-type", Tag.KEYWORD, it) }
            if (chooseCassette && "media-source" in listed) {
                printer.mediaSource(settings.cassette == Cassette.UPPER)?.let { members += IppAttribute("media-source", Tag.KEYWORD, it) }
            }
            if (settings.borderless) {
                for (edge in listOf("left", "right", "top", "bottom")) {
                    if ("media-$edge-margin" in listed) members += IppAttribute("media-$edge-margin", Tag.INTEGER, 0)
                }
            }
            return IppAttribute.collection("media-col", *members.toTypedArray())
        }
    }
}

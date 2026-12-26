package io.github.klongshore.flipside.core.status

import io.github.klongshore.flipside.core.bjnp.BjnpClient
import io.github.klongshore.flipside.core.ipp.Marker

/** The five tanks of the MX920 series, with the numbers printed on them. */
enum class Tank(val label: String, val us: String, val europe: String, internal val names: Set<String>) {
    PIGMENT_BLACK("Black for text", "PGI-250 PGBK", "PGI-550 PGBK", setOf("BK", "K", "PGBK")),
    BLACK("Black for photos", "CLI-251 BK", "CLI-551 BK", setOf("PBK", "DBK")),
    CYAN("Cyan", "CLI-251 C", "CLI-551 C", setOf("C")),
    MAGENTA("Magenta", "CLI-251 M", "CLI-551 M", setOf("M")),
    YELLOW("Yellow", "CLI-251 Y", "CLI-551 Y", setOf("Y"));

    companion object { fun named(code: String) = entries.firstOrNull { code.uppercase() in it.names } }
}

enum class InkState { FINE, LOW, EMPTY, UNKNOWN }

/** [percent] is null when the printer only says fine, low or empty. */
data class InkLevel(val name: String, val tank: Tank?, val percent: Int?, val state: InkState)

/** What the printer reports besides jobs: ink, and numbered messages. */
data class DeviceStatus(val inks: List<InkLevel>, val codes: List<String>, val raw: String)

object StatusReader {
    /** Reads Canon's status text, in either the older "TAG:value;" form or the newer XML form. */
    fun read(text: String): DeviceStatus = if (text.trimStart().startsWith("<?xml")) fromXml(text) else fromTags(text)

    private fun fromTags(text: String): DeviceStatus {
        val tags = BjnpClient.parseTags(text)
        val levels = tags["CIR"].orEmpty().split(',').mapNotNull { part ->
            val percent = part.substringAfter('=', "").trim().toIntOrNull() ?: return@mapNotNull null
            part.substringBefore('=').trim() to percent.coerceIn(0, 100)
        }.toMap()
        val states = tags["CTK"].orEmpty().split("/").mapNotNull { group ->
            val fields = group.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (fields.size < 2) null else fields[0] to when (fields[1].uppercase()) {
                "SET" -> InkState.FINE
                "LOW" -> InkState.LOW
                "IO" -> InkState.EMPTY
                else -> InkState.UNKNOWN
            }
        }.toMap()
        val inks = (levels.keys + states.keys).map { name ->
            InkLevel(name, Tank.named(name), levels[name], states[name] ?: stateFor(levels[name]))
        }
        val codes = listOf("DOC" to setOf("NO", "1000", "1300"), "DWS" to setOf("NO", "1900")).flatMap { (tag, nothing) ->
            tags[tag].orEmpty().split(',').map { it.trim() }.filter { Regex("[0-9A-F]{4}").matches(it) && it !in nothing }
        }
        return DeviceStatus(inks.sortedBy { it.tank?.ordinal ?: 99 }, codes.distinct(), text)
    }

    private fun fromXml(text: String): DeviceStatus {
        val inks = Regex("""<(?:\w+:)?ink\b.*?</(?:\w+:)?ink>""", RegexOption.DOT_MATCHES_ALL).findAll(text).mapNotNull { m ->
            fun field(tag: String) = Regex("""<(?:\w+:)?$tag\b[^>]*>\s*([^<]*?)\s*<""").find(m.value)?.groupValues?.get(1)
            val name = field("color") ?: return@mapNotNull null
            val percent = field("level")?.toIntOrNull()?.coerceIn(0, 100)
            InkLevel(name, Tank.named(name) ?: Tank.entries.firstOrNull { it.label.equals(name, true) }, percent, stateFor(percent))
        }.toList()
        return DeviceStatus(inks, emptyList(), text)
    }

    fun fromMarkers(markers: List<Marker>): List<InkLevel> = markers.map { m ->
        InkLevel(m.name, Tank.named(m.name.substringAfterLast(' ').substringAfterLast('-')), m.level, stateFor(m.level))
    }

    private fun stateFor(percent: Int?) = when {
        percent == null -> InkState.UNKNOWN
        percent == 0 -> InkState.EMPTY
        percent <= 20 -> InkState.LOW
        else -> InkState.FINE
    }
}

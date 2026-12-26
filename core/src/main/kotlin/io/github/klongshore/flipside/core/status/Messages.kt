package io.github.klongshore.flipside.core.status

data class SupportCode(val code: String, val meaning: String, val fix: String)

/** The support codes the MX920 shows on its screen, from Canon's manual pages for this model. */
object SupportCodes {
    val all = listOf(
        SupportCode("1007", "The upper cassette is empty or its paper isn't lined up", "Load 4 x 6 or 5 x 7 photo paper there, print side down, then press OK on the printer."),
        SupportCode("1008", "The lower cassette is empty or its paper isn't lined up", "Load plain paper or large paper there, print side down, then press OK on the printer."),
        SupportCode("1200", "The ink cover is open", "Close the cover."),
        SupportCode("1253", "The paper output tray didn't open", "Open it by hand, then press OK."),
        SupportCode("1300", "Paper is jammed in the output slot", "Pull the paper out slowly, then press OK."),
        SupportCode("1304", "Paper jammed while the printer was turning it over", "Open the rear cover and the transport unit cover and take the paper out."),
        SupportCode("1310", "This paper size can't be turned over", "Use Letter, A4, A5 or B5 for double-sided printing."),
        SupportCode("1311", "Paper from the upper cassette is jammed", "Check the rear cover first, then the cassettes."),
        SupportCode("1312", "Paper from the lower cassette is jammed", "Check the rear cover first, then the cassettes."),
        SupportCode("1313", "A printed sheet was pulled back in", "Open the rear cover and take it out."),
        SupportCode("1401", "The print head may be damaged", "This needs service."),
        SupportCode("1403", "The print head has a fault", "This needs service."),
        SupportCode("1410", "An ink tank isn't recognized", "Replace the tank whose lamp is off."),
        SupportCode("1411", "An ink tank isn't recognized", "Replace the tank whose lamp is off."),
        SupportCode("1600", "An ink tank has probably run out", "Replace the tank whose lamp flashes. Pressing OK finishes the current job."),
        SupportCode("1660", "An ink tank isn't installed", "Fit the missing tank."),
        SupportCode("1680", "An ink tank is in the wrong place", "Match each tank to its label."),
        SupportCode("1681", "Two tanks of the same color are installed", "Match each tank to its label."),
        SupportCode("1683", "The printer can't tell how much ink is left", "Replace the tank, or hold Stop for 5 seconds to print without ink detection."),
        SupportCode("1684", "An ink tank isn't recognized", "Take it out and push it in again until it clicks."),
        SupportCode("1688", "An ink tank is empty", "Replace the tank. Holding Stop for 5 seconds prints anyway, but Canon warns that this can damage the printer."),
        SupportCode("1700", "The ink absorber is almost full", "You can press OK and go on, but plan for service."),
        SupportCode("1701", "The ink absorber is almost full", "You can press OK and go on, but plan for service."),
        SupportCode("2001", "A device in the USB port isn't supported", "Take it out."),
        SupportCode("2700", "An earlier scan or copy ended with an error", "Press OK, take any paper out of the feeder and try again."),
        SupportCode("2801", "Paper is jammed in the document feeder", "Open the feeder cover and take it out."),
        SupportCode("5100", "The print head can't move", "Turn the printer off and look for something in its way."),
        SupportCode("5B00", "The printer needs service", "Canon gives no other step for this code."),
        SupportCode("6000", "The printer has a fault", "Unplug it, wait a moment and plug it in again."),
        SupportCode("B200", "The printer has a fault", "Turn it off and unplug it. If the code comes back, it needs service."),
    )
    private val byCode = all.associateBy { it.code }

    fun find(code: String): SupportCode? = byCode[code.trim().uppercase()]

    fun manualPage(code: String) = "https://ij.manual.canon/ij/webmanual/ErrorCode/MX920%20series/EN/ERR/${code.trim().uppercase()}.html"
}

/** Turns the standard printer-state keywords into sentences. */
object PrinterMessages {
    private val known = listOf(
        "media-empty" to "The printer is out of paper. Load the cassette, then press OK on the printer.",
        "media-needed" to "The printer needs paper. Load the cassette, then press OK on the printer.",
        "media-jam" to "Paper is jammed. The printer's screen shows where.",
        "media-low" to "The paper is running low.",
        "input-tray-missing" to "A cassette isn't pushed in all the way.",
        "output-area-full" to "The output tray is full.",
        "cover-open" to "A cover is open. Close it to go on.",
        "door-open" to "A cover is open. Close it to go on.",
        "interlock-open" to "A cover is open. Close it to go on.",
        "marker-supply-empty" to "An ink tank is empty. The printer's screen shows which one.",
        "marker-supply-low" to "Ink is running low.",
        "marker-waste-full" to "The ink absorber is full, and the printer needs service.",
        "marker-waste-almost-full" to "The ink absorber is almost full.",
        "paused" to "The printer is paused.",
        "stopped" to "The printer has stopped. Check its screen.",
        "shutdown" to "The printer is turning off.",
        "connecting-to-device" to "The printer is getting ready.",
        "other" to "The printer needs attention. Check its screen.",
    )

    fun describe(reason: String): String {
        val key = reason.removeSuffix("-error").removeSuffix("-warning").removeSuffix("-report")
        return known.firstOrNull { key.startsWith(it.first) }?.second ?: "The printer reports \"${key.replace('-', ' ')}\"."
    }
}

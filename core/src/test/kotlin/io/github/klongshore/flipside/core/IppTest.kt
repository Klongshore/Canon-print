package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.ipp.*
import io.github.klongshore.flipside.core.layout.*
import org.junit.Assert.*
import org.junit.Test

class IppTest {
    private fun info(vararg attributes: IppAttribute) = PrinterInfo(attributes.associateBy { it.name })
    private val urf = IppAttribute("urf-supported", Tag.KEYWORD, "V1.2", "CP1", "PQ4-5", "RS600", "SRGB24", "W8", "OB9", "OFU0", "DM3", "IS11-13")

    @Test fun messageWithEveryValueKind_encodedAndDecoded_isTheSame() {
        val message = IppMessage(Operation.PRINT_JOB, 7, listOf(
            IppGroup(Tag.OPERATION, listOf(IppAttribute("attributes-charset", Tag.CHARSET, "utf-8"), IppAttribute("job-name", Tag.NAME, "Grüße"))),
            IppGroup(Tag.JOB, listOf(
                IppAttribute("copies", Tag.INTEGER, -3), IppAttribute("ok", Tag.BOOLEAN, true), IppAttribute("r", Tag.RANGE, 1..5),
                IppAttribute("res", Tag.RESOLUTION, Resolution(600, 600), Resolution(300, 300)),
                IppAttribute.collection("media-col", IppAttribute.collection("media-size", IppAttribute("x-dimension", Tag.INTEGER, 21590)), IppAttribute("media-type", Tag.KEYWORD, "stationery", "photographic")),
                IppAttribute("sides", Tag.KEYWORD, "two-sided-long-edge"),
            )),
        ))
        assertEquals(message, IppMessage.decode(message.encode().inputStream()))
    }

    @Test fun simpleRequest_encoded_matchesTheStandardsBytes() {
        val bytes = IppMessage(Operation.GET_PRINTER_ATTRIBUTES, 1, listOf(IppGroup(Tag.OPERATION, listOf(IppAttribute("attributes-charset", Tag.CHARSET, "utf-8"))))).encode()
        val expected = "0101000b00000001" + "01" + "47" + "0012" + "attributes-charset".toByteArray().joinToString("") { "%02x".format(it) } + "0005" + "7574662d38" + "03"
        assertEquals(expected, bytes.joinToString("") { "%02x".format(it) })
    }

    @Test fun mx920Listing_read_givesTwoSidedAnd600Dpi() {
        val p = info(urf, IppAttribute("sides-supported", Tag.KEYWORD, "one-sided", "two-sided-long-edge"))
        assertTrue(p.saysDuplex); assertTrue(p.takesUrf); assertTrue(p.color)
        assertEquals(600, p.dpi)
        assertEquals(listOf(4, 5), p.qualities)
        assertEquals(SheetBack.ROTATED, p.sheetBack)
        assertEquals(13, p.inputSlot(upper = false)); assertEquals(11, p.inputSlot(upper = true))
    }

    @Test fun rotatedBacks_longEdge_areTurnedAndShortEdgeAreNot() {
        assertTrue(PrinterInfo.turnsBack(SheetBack.ROTATED, Duplex.LONG_EDGE))
        assertFalse(PrinterInfo.turnsBack(SheetBack.ROTATED, Duplex.SHORT_EDGE))
        assertFalse(PrinterInfo.turnsBack(SheetBack.NORMAL, Duplex.LONG_EDGE))
        assertTrue(PrinterInfo.turnsBack(SheetBack.MANUAL_TUMBLE, Duplex.SHORT_EDGE))
    }

    @Test fun twoSidedPlainLetter_ticketed_asksForLowerCassetteInPrintersWords() {
        val p = info(urf, IppAttribute("media-col-supported", Tag.KEYWORD, "media-size", "media-type", "media-source"),
            IppAttribute("media-type-supported", Tag.KEYWORD, "stationery", "photographic-glossy"), IppAttribute("media-source-supported", Tag.KEYWORD, "top", "bottom"))
        val a = JobTicket.of("x", "image/urf", PrintSettings(duplex = Duplex.LONG_EDGE), p).attributes.associateBy { it.name }
        assertEquals(listOf("two-sided-long-edge"), a["sides"]!!.strings)
        assertEquals("{media-size={x-dimension=21590 y-dimension=27940} media-type=stationery media-source=bottom}", a["media-col"]!!.strings.single())
        assertNull("can't send both", a["media"])
    }

    @Test fun printerWithoutMediaCollection_ticketed_getsPlainPaperName() {
        val a = JobTicket.of("x", "image/urf", PrintSettings(paper = PaperSize.A4), info(urf)).attributes.associateBy { it.name }
        assertEquals(listOf("iso_a4_210x297mm"), a["media"]!!.strings)
        assertNull(a["media-col"])
    }

    @Test fun unlistedPaperType_ticketed_isLeftOutOrGeneric() {
        val p = info(IppAttribute("media-type-supported", Tag.KEYWORD, "photographic"))
        assertEquals("photographic", p.mediaType(PaperType.SEMI_GLOSS.ippNames))
        assertNull(p.mediaType(PaperType.PLAIN.ippNames))
    }
}

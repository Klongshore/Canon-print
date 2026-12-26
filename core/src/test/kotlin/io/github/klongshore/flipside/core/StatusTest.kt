package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.status.*
import org.junit.Assert.*
import org.junit.Test

class StatusTest {
    @Test fun tagStatus_read_givesFiveTanks() {
        val s = StatusReader.read("BST:00;DWS:1501,1900;DOC:NO;CIR:BK=70,PBK=80,Y=50,M=10,C=0;CTK:BK,SET,/,Y,LOW;")
        assertEquals(listOf(Tank.PIGMENT_BLACK, Tank.BLACK, Tank.CYAN, Tank.MAGENTA, Tank.YELLOW), s.inks.map { it.tank })
        assertEquals(listOf(70, 80, 0, 10, 50), s.inks.map { it.percent })
        assertEquals(listOf(InkState.FINE, InkState.FINE, InkState.EMPTY, InkState.LOW, InkState.LOW), s.inks.map { it.state })
        assertEquals(listOf("1501"), s.codes)
    }

    @Test fun statusWithoutInk_read_givesNoLevelsRatherThanZero() {
        assertTrue(StatusReader.read("BST:00;DOC:1688;").inks.isEmpty())
        assertEquals(listOf("1688"), StatusReader.read("BST:00;DOC:1688;").codes)
    }

    @Test fun xmlStatus_read_givesLevels() {
        val xml = """<?xml version="1.0"?><cmd xmlns:ivec="x"><ivec:ink><ivec:color>C</ivec:color><ivec:level>40</ivec:level></ivec:ink></cmd>"""
        assertEquals(InkLevel("C", Tank.CYAN, 40, InkState.FINE), StatusReader.read(xml).inks.single())
    }

    @Test fun knownCodes_lookedUp_haveMeaningAndFix() {
        assertTrue(SupportCodes.find("1304")!!.meaning.contains("turning it over"))
        assertNotNull(SupportCodes.find(" 5b00 "))
        assertNull(SupportCodes.find("1003"))
    }

    @Test fun printerReasons_described_inPlainWords() {
        assertTrue(PrinterMessages.describe("media-empty-error").contains("out of paper"))
        assertTrue(PrinterMessages.describe("com-canon-odd-thing-warning").contains("com canon odd thing"))
    }
}

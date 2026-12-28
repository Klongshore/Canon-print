package io.github.klongshore.flipside.core

import io.github.klongshore.flipside.core.layout.*
import org.junit.Assert.*
import org.junit.Test

class LayoutTest {
    private val letter = SourceSize(612.0, 792.0, 72.0)

    @Test fun fivePages_plannedTwoSided_threeSheetsWithBlankLastBack() {
        assertEquals(listOf(Sheet(0, 1), Sheet(2, 3), Sheet(4, null)), SheetPlanner.plan(5, duplex = true))
    }

    @Test fun threePages_plannedOneSided_oneSheetEach() {
        assertEquals(listOf(Sheet(0, null), Sheet(1, null), Sheet(2, null)), SheetPlanner.plan(3, duplex = false))
    }

    @Test fun oddPagesAndTwoCopies_plannedTwoSided_secondCopyStartsOnNewSheet() {
        assertEquals(listOf(Sheet(0, 1), Sheet(2, null), Sheet(0, 1), Sheet(2, null)), SheetPlanner.plan(3, true, copies = 2))
    }

    @Test fun fiveTwoSidedSheets_splitIntoFourPageJobs_neverSplitsASheet() {
        val batches = SheetPlanner.batches(SheetPlanner.plan(10, true), true, 4)
        assertEquals(listOf(2, 2, 1), batches.map { it.size })
    }

    @Test fun twoSidedSheets_onePagePerJob_stillKeepsBothSidesTogether() {
        assertEquals(3, SheetPlanner.batches(SheetPlanner.plan(6, true), true, 1).size)
    }

    @Test fun sheets_noLimitPerJob_oneBatch() {
        assertEquals(1, SheetPlanner.batches(SheetPlanner.plan(50, true), true, 0).size)
    }

    @Test fun fivePages_plannedForGuidedFlip_frontsLastFirstAndABlankLastBack() {
        val sheets = SheetPlanner.plan(5, duplex = true)
        assertEquals(listOf(4, 2, 0), GuidedFlip.fronts(sheets).map { it.front })
        assertEquals(listOf(1, 3, null), GuidedFlip.backs(sheets).map { it.front })
        assertTrue(GuidedFlip.turnsBack(Duplex.LONG_EDGE)); assertFalse(GuidedFlip.turnsBack(Duplex.SHORT_EDGE))
        assertFalse(GuidedFlip.turnsBack(Duplex.LONG_EDGE, opposite = true))
    }

    @Test fun validRanges_parsed_givePagesInOrder() {
        assertEquals(listOf(0, 1, 2, 4, 7, 8, 9), PageRange.parse("1-3, 5, 8-", 10))
        assertEquals(listOf(0, 1), PageRange.parse("-2", 10))
        assertEquals((0..9).toList(), PageRange.parse(" ", 10))
    }

    @Test fun badRanges_parsed_giveNull() {
        for (text in listOf("0", "11", "3-2", "a", "1,,2", "-", "5-11")) assertNull(text, PageRange.parse(text, 10))
    }

    @Test fun letterPageOnLetter_actualSize_fillsSheetExactly() {
        val side = Placement.sides(listOf(letter), PrintSettings(scaling = Scaling.ACTUAL), 600).single()
        assertEquals(5100, side.width)
        assertEquals(6600, side.height)
        val box = Box(0.0, 0.0, 612.0, 792.0).map(side.cells[0].transform)
        assertEquals(0.0, box.left, 0.01); assertEquals(5100.0, box.right, 0.01)
        assertEquals(0.0, box.top, 0.01); assertEquals(6600.0, box.bottom, 0.01)
    }

    @Test fun letterPage_fitted_staysInsidePrintableArea() {
        val side = Placement.sides(listOf(letter), PrintSettings(duplex = Duplex.LONG_EDGE), 600).single()
        val box = Box(0.0, 0.0, 612.0, 792.0).map(side.cells[0].transform)
        val clip = side.cells[0].clip
        assertTrue(box.left >= clip.left - 0.01 && box.right <= clip.right + 0.01 && box.top >= clip.top - 0.01 && box.bottom <= clip.bottom + 0.01)
        assertEquals("5 mm at the top when two-sided", 118.0, clip.top, 0.5)
    }

    @Test fun testSheetLines_printedAtActualSize_areNotTrimmed() {
        for (paper in listOf(PaperSize.LETTER, PaperSize.A4)) {
            val page = SourceSize(paper.width * 72 / 2540.0, paper.height * 72 / 2540.0, 72.0)
            val cell = Placement.sides(listOf(page), PrintSettings(paper = paper, duplex = Duplex.LONG_EDGE, scaling = Scaling.ACTUAL), 600).single().cells[0]
            val lines = EdgeLines.of(paper, Duplex.LONG_EDGE)
            assertEquals(3, lines.size)
            for (line in lines) {
                val half = EdgeLines.STROKE / 2
                val outer = Box(line.left - half, line.top - half, line.right + half, line.bottom + half).map(cell.transform)
                assertTrue("$paper $outer in ${cell.clip}", outer.left >= cell.clip.left && outer.top >= cell.clip.top && outer.right <= cell.clip.right && outer.bottom <= cell.clip.bottom)
            }
            assertTrue("the outer line is at the limit", lines[0].map(cell.transform).left - cell.clip.left < 8)
        }
    }

    @Test fun lineFiveMillimetresIn_twoSidedLetter_isLostAtTheSidesAndHalvedAtTheTop() {
        val clip = Placement.sides(listOf(letter), PrintSettings(duplex = Duplex.LONG_EDGE, scaling = Scaling.ACTUAL), 600).single().cells[0].clip
        val middle = 5 * 600 / 25.4
        val half = 0.6 / 2 * 600 / 72
        assertTrue("nothing left at the side", middle + half < clip.left)
        assertEquals("about half left at the top", half, middle + half - clip.top, 0.5)
    }

    @Test fun widePhoto_fittedOnTallPaper_turnedSideways() {
        val side = Placement.sides(listOf(SourceSize(3000.0, 2000.0)), PrintSettings(), 600).single()
        val t = side.cells[0].transform
        val (topLeftX, topLeftY) = t.map(0.0, 0.0)
        val (topRightX, topRightY) = t.map(3000.0, 0.0)
        assertEquals("top edge of the photo runs along the left of the sheet", topLeftX, topRightX, 0.01)
        assertTrue(topRightY < topLeftY)
    }

    @Test fun photo_filled_coversWholeAreaWithoutStretching() {
        val s = PrintSettings(paper = PaperSize.PHOTO_4X6, type = PaperType.GLOSSY, borderless = true, scaling = Scaling.FILL)
        val side = Placement.sides(listOf(SourceSize(4000.0, 3000.0)), s, 600).single()
        val box = Box(0.0, 0.0, 4000.0, 3000.0).map(side.cells[0].transform)
        assertTrue(box.left <= 0.01 && box.top <= 0.01 && box.right >= side.width - 0.01 && box.bottom >= side.height - 0.01)
        assertEquals(4.0 / 3, box.height / box.width, 0.0001)
    }

    @Test fun halfTurn_applied_mapsTopLeftToBottomRight() {
        val side = Placement.sides(listOf(letter), PrintSettings(scaling = Scaling.ACTUAL), 600).single().turned()
        val (x, y) = side.cells[0].transform.map(0.0, 0.0)
        assertEquals(5100.0, x, 0.01); assertEquals(6600.0, y, 0.01)
    }

    @Test fun halfTurnTwice_applied_changesNothing() {
        val side = Placement.sides(listOf(letter, letter), PrintSettings(pagesPerSide = 2), 600).single()
        val again = side.turned().turned()
        side.cells.zip(again.cells).forEach { (a, b) ->
            val (x1, y1) = a.transform.map(100.0, 50.0); val (x2, y2) = b.transform.map(100.0, 50.0)
            assertEquals(x1, x2, 0.001); assertEquals(y1, y2, 0.001); assertEquals(a.clip.left, b.clip.left, 0.001)
        }
    }

    @Test fun fiveTallPages_twoPerSide_readLeftToRightWhenSheetIsTurned() {
        val sides = Placement.sides(List(5) { letter }, PrintSettings(pagesPerSide = 2), 600)
        assertEquals(listOf(2, 2, 1), sides.map { it.cells.size })
        // The top of each page points left, so turning the sheet a quarter right puts its bottom half on the left.
        assertTrue(sides[0].cells[0].clip.top > sides[0].cells[1].clip.top)
    }

    @Test fun fourTallPages_fourPerSide_readInRows() {
        val c = Placement.sides(List(4) { letter }, PrintSettings(pagesPerSide = 4), 600).single().cells.map { it.clip }
        assertTrue(c[0].left < c[1].left && c[0].top == c[1].top && c[2].top > c[0].top && c[3].left > c[2].left)
    }

    @Test fun photoPaperWithTwoSided_checked_becomesOneSidedAndSaysWhy() {
        val (s, notes) = PrintSettings(paper = PaperSize.LETTER, type = PaperType.GLOSSY, duplex = Duplex.LONG_EDGE).checked()
        assertEquals(Duplex.OFF, s.duplex)
        assertTrue(notes.single().contains("plain paper only"))
    }

    @Test fun legalWithTwoSided_checked_becomesOneSided() {
        assertEquals(Duplex.OFF, PrintSettings(paper = PaperSize.LEGAL, duplex = Duplex.LONG_EDGE).checked().first.duplex)
    }

    @Test fun plainLetterTwoSided_checked_isKeptWithoutNotes() {
        val wanted = PrintSettings(duplex = Duplex.SHORT_EDGE)
        assertEquals(wanted to emptyList<String>(), wanted.checked())
    }

    @Test fun plainTypeOnPhotoSize_checked_switchesToPhotoPaper() {
        assertTrue(PrintSettings(paper = PaperSize.PHOTO_4X6).checked().first.type.isPhoto)
    }

    @Test fun borderlessOnPlain_checked_getsBorders() {
        assertFalse(PrintSettings(borderless = true).checked().first.borderless)
    }

    @Test fun everyPaperSize_hasAPaperTypeAndTypeFitsItsCassette() {
        for (size in PaperSize.entries) {
            val types = PaperType.entries.filter { size in it.sizes }
            assertTrue(size.name, types.isNotEmpty())
            if (size.cassette == Cassette.UPPER) assertTrue(size.name, types.all { it.upperCassette })
        }
    }

    @Test fun nearlyLetter_matched_findsLetter() {
        assertEquals(PaperSize.LETTER, PaperSize.closestTo(27940, 21590))
        assertEquals(PaperSize.A4, PaperSize.closestTo(20990, 29690))
        assertNull(PaperSize.closestTo(30000, 42000))
    }
}

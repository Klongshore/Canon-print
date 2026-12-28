package io.github.klongshore.flipside.print

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import io.github.klongshore.flipside.core.layout.Duplex
import io.github.klongshore.flipside.core.layout.EdgeLines
import io.github.klongshore.flipside.core.layout.PaperSize
import java.io.File
import kotlin.math.roundToInt

/** Draws the sheets that show how the printer behaves. */
object TestPages {
    /** Two pages the size of [paper] that make it obvious which side is which and which way up it is. */
    fun twoSided(file: File, paper: PaperSize) = write(file) { doc ->
        val w = (paper.width * 72 / 2540.0).roundToInt()
        val h = (paper.height * 72 / 2540.0).roundToInt()
        page(doc, w, h) { c ->
            side(c, paper, "1", "FRONT", "Turn the sheet over from right to left, like a page in a book.", Color.rgb(15, 76, 92))
        }
        page(doc, w, h) { c ->
            side(c, paper, "2", "BACK", "This arrow should also point up, and it should be on the back of page 1.", Color.rgb(200, 90, 30))
        }
    }

    /** A sheet for checking colours and fine lines, instead of the printer's own nozzle pattern. */
    fun colors(file: File) = write(file) { doc ->
        page(doc, 612, 792) { c ->
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; typeface = Typeface.DEFAULT_BOLD }
            c.drawText("Color and line check", 60f, 70f, text)
            text.textSize = 12f; text.typeface = Typeface.DEFAULT
            c.drawText("Gaps or stripes in a block usually mean that color needs a head cleaning.", 60f, 92f, text)
            val inks = listOf("Cyan" to Color.CYAN, "Magenta" to Color.MAGENTA, "Yellow" to Color.YELLOW, "Black" to Color.BLACK, "Red" to Color.RED, "Green" to Color.GREEN, "Blue" to Color.BLUE)
            inks.forEachIndexed { i, (name, color) ->
                val y = 120f + i * 56
                c.drawText(name, 60f, y + 26, text)
                for (step in 0 until 5) {
                    val part = 1f - step * 0.2f
                    fun mix(v: Int) = (255 - (255 - v) * part).toInt()
                    c.drawRect(140f + step * 82, y, 214f + step * 82, y + 42, Paint().apply { this.color = Color.rgb(mix(Color.red(color)), mix(Color.green(color)), mix(Color.blue(color))) })
                }
            }
            val line = Paint().apply { color = Color.BLACK }
            listOf(0.24f, 0.5f, 1f, 2f).forEachIndexed { i, w ->
                line.strokeWidth = w
                for (k in 0 until 24) c.drawLine(60f + i * 125 + k * 4.5f, 540f, 60f + i * 125 + k * 4.5f, 600f, line)
            }
            listOf(6f, 8f, 10f, 14f).forEachIndexed { i, size ->
                text.textSize = size
                c.drawText("The quick brown fox jumps over the lazy dog, ${size.toInt()} pt", 60f, 630f + i * 20, text)
            }
        }
    }

    private fun side(c: Canvas, paper: PaperSize, number: String, name: String, hint: String, color: Int) {
        val middle = c.width / 2f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        c.drawPath(Path().apply { moveTo(middle, 70f); lineTo(middle + 70, 160f); lineTo(middle - 70, 160f); close() }, fill)
        c.drawRect(middle - 20, 158f, middle + 20, 210f, fill)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        text.textSize = 230f; c.drawText(number, middle, 420f, text)
        text.textSize = 44f; c.drawText(name, middle, 490f, text)
        text.typeface = Typeface.DEFAULT; text.textSize = 15f; text.color = Color.BLACK
        c.drawText(hint, middle, 530f, text)
        val m = paper.marginsFor(false, Duplex.LONG_EDGE)
        text.textSize = 12f
        c.drawText("The outer line is as close to the edge as the printer can print on this paper:", middle, 560f, text)
        c.drawText("${mm(m.left)} mm from the sides, ${mm(m.top)} mm from the top and bottom. The other two are 10 and 15 mm in.", middle, 576f, text)
        c.drawText("Top left corner of page $number", 150f, 60f, text)
        val line = Paint().apply { this.color = Color.GRAY; style = Paint.Style.STROKE; strokeWidth = EdgeLines.STROKE.toFloat() }
        for (b in EdgeLines.of(paper, Duplex.LONG_EDGE)) c.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), line)
    }

    /** Hundredths of a millimetre as "6.4" or "5". */
    private fun mm(hundredths: Int) = (hundredths / 100.0).toString().removeSuffix(".0")

    private fun page(doc: PdfDocument, w: Int, h: Int, draw: (Canvas) -> Unit) {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, doc.pages.size + 1).create())
        draw(page.canvas)
        doc.finishPage(page)
    }

    private fun write(file: File, build: (PdfDocument) -> Unit): File {
        file.parentFile?.mkdirs()
        val doc = PdfDocument()
        try { build(doc); file.outputStream().use { doc.writeTo(it) } } finally { doc.close() }
        return file
    }
}

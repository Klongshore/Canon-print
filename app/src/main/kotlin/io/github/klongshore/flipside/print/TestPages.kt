package io.github.klongshore.flipside.print

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File

/** Draws the sheets that show how the printer behaves. */
object TestPages {
    /** Two Letter pages that make it obvious which side is which and which way up it is. */
    fun twoSided(file: File) = write(file) { doc ->
        page(doc, 612, 792) { c ->
            side(c, "1", "FRONT", "Turn the sheet over from right to left, like a page in a book.", Color.rgb(15, 76, 92))
        }
        page(doc, 612, 792) { c ->
            side(c, "2", "BACK", "This arrow should also point up, and it should be on the back of page 1.", Color.rgb(200, 90, 30))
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

    private fun side(c: Canvas, number: String, name: String, hint: String, color: Int) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        c.drawPath(Path().apply { moveTo(306f, 70f); lineTo(376f, 160f); lineTo(236f, 160f); close() }, fill)
        c.drawRect(286f, 158f, 326f, 210f, fill)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        text.textSize = 230f; c.drawText(number, 306f, 420f, text)
        text.textSize = 44f; c.drawText(name, 306f, 490f, text)
        text.typeface = Typeface.DEFAULT; text.textSize = 15f; text.color = Color.BLACK
        c.drawText(hint, 306f, 530f, text)
        text.textSize = 12f
        c.drawText("The lines below are 5, 10 and 15 mm from each edge. They show how close to the edge it prints.", 306f, 560f, text)
        c.drawText("Top left corner of page $number", 150f, 60f, text)
        val line = Paint().apply { this.color = Color.GRAY; style = Paint.Style.STROKE; strokeWidth = 0.6f }
        for (mm in listOf(5, 10, 15)) { val d = mm * 72f / 25.4f; c.drawRect(d, d, 612 - d, 792 - d, line) }
    }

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

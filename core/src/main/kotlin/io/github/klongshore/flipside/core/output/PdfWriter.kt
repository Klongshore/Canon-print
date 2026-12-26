package io.github.klongshore.flipside.core.output

import java.io.File
import java.io.OutputStream
import java.util.Locale

/** The part of a picture to keep, as fractions of its width and height. */
data class Crop(val left: Double = 0.0, val top: Double = 0.0, val right: Double = 1.0, val bottom: Double = 1.0) {
    val isWhole get() = left <= 0.0 && top <= 0.0 && right >= 1.0 && bottom >= 1.0
}

/** A JPEG that becomes one PDF page. Cropping comes first, then [quarterTurns] clockwise. */
data class PdfPage(
    val jpeg: File, val width: Int, val height: Int, val channels: Int, val dpi: Int,
    val quarterTurns: Int = 0, val crop: Crop = Crop(),
)

/** Writes scans as a PDF. The pictures go in as they are, so nothing loses quality. */
object PdfWriter {
    fun write(out: OutputStream, pages: List<PdfPage>, title: String = "") {
        val pdf = Output(out)
        val objects = ArrayList<Long>()
        fun begin(): Int { objects += pdf.at; return objects.size.also { pdf.text("$it 0 obj\n") } }

        pdf.text("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n")
        begin(); pdf.text("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        begin(); pdf.text("<< /Type /Pages /Count ${pages.size} /Kids [${pages.indices.joinToString(" ") { "${4 + it * 3} 0 R" }}] >>\nendobj\n")
        begin(); pdf.text("<< /Title ${string(title)} /Producer (Flipside Print) >>\nendobj\n")
        for (p in pages) {
            val fullW = p.width * 72.0 / p.dpi
            val fullH = p.height * 72.0 / p.dpi
            // PDF measures from the bottom, so the crop's top edge is the larger number.
            val box = listOf(p.crop.left * fullW, (1 - p.crop.bottom) * fullH, p.crop.right * fullW, (1 - p.crop.top) * fullH).joinToString(" ") { num(it) }
            val id = begin()
            pdf.text("<< /Type /Page /Parent 2 0 R /MediaBox [$box] /Rotate ${Math.floorMod(p.quarterTurns, 4) * 90} " +
                "/Resources << /XObject << /Im0 ${id + 2} 0 R >> >> /Contents ${id + 1} 0 R >>\nendobj\n")
            val drawing = "q ${num(fullW)} 0 0 ${num(fullH)} 0 0 cm /Im0 Do Q"
            begin(); pdf.text("<< /Length ${drawing.length} >>\nstream\n$drawing\nendstream\nendobj\n")
            begin(); pdf.text("<< /Type /XObject /Subtype /Image /Width ${p.width} /Height ${p.height} /BitsPerComponent 8 " +
                "/ColorSpace /${if (p.channels == 3) "DeviceRGB" else "DeviceGray"} /Filter /DCTDecode /Length ${p.jpeg.length()} >>\nstream\n")
            p.jpeg.inputStream().use { pdf.copy(it) }
            pdf.text("\nendstream\nendobj\n")
        }
        val table = pdf.at
        pdf.text("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        objects.forEach { pdf.text(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
        pdf.text("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R /Info 3 0 R >>\nstartxref\n$table\n%%EOF\n")
    }

    private fun num(v: Double) = String.format(Locale.ROOT, "%.3f", v)

    private fun string(text: String) = "<FEFF" + text.toByteArray(Charsets.UTF_16BE).joinToString("") { "%02X".format(it) } + ">"

    private class Output(private val out: OutputStream) {
        var at = 0L
        fun text(s: String) { val b = s.toByteArray(Charsets.ISO_8859_1); out.write(b); at += b.size }
        fun copy(input: java.io.InputStream) { at += input.copyTo(out) }
    }
}

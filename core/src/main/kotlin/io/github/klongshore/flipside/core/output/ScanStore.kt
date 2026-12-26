package io.github.klongshore.flipside.core.output

import io.github.klongshore.flipside.core.scan.ScanSink
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile

/** Changes to brightness on the way from the scanner to the file. */
class Tone private constructor(private val table: ByteArray) {
    fun apply(row: ByteArray) { for (i in row.indices) row[i] = table[row[i].toInt() and 255] }

    companion object {
        val PHOTO = Tone(ByteArray(256) { it.toByte() })

        /** Makes near-white paper white and near-black ink black, which also hides print showing through. */
        val DOCUMENT = levels(24, 226)

        val BLACK_WHITE = Tone(ByteArray(256) { if (it < 150) 0 else -1 })

        /** Everything up to [black] becomes black and everything from [white] becomes white. */
        fun levels(black: Int, white: Int) = Tone(ByteArray(256) { ((it - black) * 255 / (white - black)).coerceIn(0, 255).toByte() })

        /** For copies: -4 is lightest and 4 is darkest. */
        fun copyDensity(step: Int): Tone = levels((24 + step * 14).coerceAtLeast(0), (226 + step * 7).coerceAtMost(255))
    }
}

data class ScannedPage(val jpeg: File, val width: Int, val height: Int, val channels: Int, val dpi: Int)

/**
 * Keeps scanned pages as JPEG files in [folder]. Rows go to a temporary file first, because the
 * length of a page and whether it needs turning are only known once it has ended.
 */
class ScanStore(
    private val folder: File,
    private val dpi: Int,
    private val quality: Int,
    private val tone: Tone,
    private val progress: (page: Int, part: Float) -> Unit = { _, _ -> },
    private val finished: (ScannedPage) -> Unit = {},
) : ScanSink {
    private val stamp = System.currentTimeMillis()
    private val raw = File(folder, "scan-$stamp.raw")
    private var rawOut: OutputStream? = null
    private var index = 0
    private var width = 0
    private var channels = 0
    private var expected = 0
    private var rows = 0

    val pages = mutableListOf<ScannedPage>()

    override fun startPage(index: Int, width: Int, rows: Int, channels: Int) {
        this.index = index; this.width = width; this.channels = channels; expected = rows; this.rows = 0
        folder.mkdirs()
        rawOut = BufferedOutputStream(raw.outputStream(), 1 shl 18)
        progress(index, 0f)
    }

    override fun row(data: ByteArray) {
        rawOut?.write(data)
        if (++rows % 64 == 0) progress(index, rows.toFloat() / expected)
    }

    override fun endPage(rows: Int, upsideDown: Boolean) {
        rawOut?.close(); rawOut = null
        if (rows > 0) {
            val file = File(folder, "scan-$stamp-%03d.jpg".format(index + 1))
            encode(file, rows, upsideDown)
            ScannedPage(file, width, rows, channels, dpi).also { pages += it; finished(it) }
        }
        raw.delete()
    }

    /** Clears up after a scan that ended early. Pages that were complete stay. */
    fun abandon() { rawOut?.close(); rawOut = null; raw.delete() }

    private fun encode(file: File, rows: Int, upsideDown: Boolean) {
        val stride = width * channels
        val perRead = maxOf(1, (1 shl 20) / stride)
        val chunk = ByteArray(perRead * stride)
        val row = ByteArray(stride)
        BufferedOutputStream(file.outputStream()).use { out ->
            val jpeg = JpegWriter(out, width, rows, channels, quality, dpi)
            RandomAccessFile(raw, "r").use { input ->
                var done = 0
                while (done < rows) {
                    val n = minOf(perRead, rows - done)
                    val first = if (upsideDown) rows - done - n else done
                    input.seek(first.toLong() * stride)
                    input.readFully(chunk, 0, n * stride)
                    for (i in 0 until n) {
                        val from = (if (upsideDown) n - 1 - i else i) * stride
                        System.arraycopy(chunk, from, row, 0, stride)
                        if (upsideDown) mirror(row)
                        tone.apply(row)
                        jpeg.writeRow(row)
                    }
                    done += n
                }
            }
            jpeg.finish()
        }
    }

    private fun mirror(row: ByteArray) {
        var a = 0
        var b = row.size - channels
        while (a < b) {
            for (c in 0 until channels) { val t = row[a + c]; row[a + c] = row[b + c]; row[b + c] = t }
            a += channels; b -= channels
        }
    }
}

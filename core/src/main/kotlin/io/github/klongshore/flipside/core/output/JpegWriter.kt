package io.github.klongshore.flipside.core.output

import java.io.OutputStream
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A baseline JPEG encoder that takes one row at a time. Android's own needs the whole picture in
 * memory, which for a 600 dpi page is over 130 MB.
 */
class JpegWriter(
    private val out: OutputStream,
    private val width: Int,
    private val height: Int,
    private val channels: Int,
    quality: Int = 85,
    dpi: Int = 300,
) {
    // Colour detail is halved in both directions, as cameras do, except at the highest qualities.
    private val sampling = if (channels == 3 && quality < 92) 2 else 1
    private val block = 8 * sampling
    private val lumaTable = scaled(LUMA, quality)
    private val chromaTable = scaled(CHROMA, quality)
    private val lumaSteps = steps(lumaTable)
    private val chromaSteps = steps(chromaTable)

    private val paddedWidth = (width + block - 1) / block * block
    private val planes = Array(channels) { Array(block) { FloatArray(paddedWidth) } }
    private val lastDc = IntArray(channels)
    private var buffered = 0
    private var rows = 0
    private val work = FloatArray(64)
    private val quantized = IntArray(64)

    private var bits = 0
    private var bitCount = 0
    private val buffer = ByteArray(32 * 1024)
    private var used = 0

    init {
        require(width in 1..65_535 && height in 1..65_535 && (channels == 1 || channels == 3))
        writeHeaders(dpi)
    }

    fun writeRow(row: ByteArray) {
        check(rows < height) { "Too many rows" }
        if (channels == 1) {
            val y = planes[0][buffered]
            for (x in 0 until width) y[x] = (row[x].toInt() and 255) - 128f
            y.fill(y[width - 1], width, paddedWidth)
        } else {
            val y = planes[0][buffered]; val cb = planes[1][buffered]; val cr = planes[2][buffered]
            var i = 0
            for (x in 0 until width) {
                val r = (row[i].toInt() and 255).toFloat(); val g = (row[i + 1].toInt() and 255).toFloat(); val b = (row[i + 2].toInt() and 255).toFloat()
                y[x] = 0.299f * r + 0.587f * g + 0.114f * b - 128f
                cb[x] = -0.168736f * r - 0.331264f * g + 0.5f * b
                cr[x] = 0.5f * r - 0.418688f * g - 0.081312f * b
                i += 3
            }
            for (p in planes) p[buffered].fill(p[buffered][width - 1], width, paddedWidth)
        }
        rows++
        if (++buffered == block) encodeBand()
    }

    fun finish() {
        check(rows == height) { "Picture has $rows of $height rows" }
        if (buffered > 0) {
            for (p in planes) for (r in buffered until block) p[buffered - 1].copyInto(p[r])
            encodeBand()
        }
        while (bitCount % 8 != 0) putBits(1, 1)
        putRaw(0xff); putRaw(0xd9)
        flush()
    }

    private fun encodeBand() {
        var x = 0
        while (x < paddedWidth) {
            for (by in 0 until sampling) for (bx in 0 until sampling) {
                for (r in 0 until 8) planes[0][by * 8 + r].copyInto(work, r * 8, x + bx * 8, x + bx * 8 + 8)
                encodeBlock(0, lumaSteps, DC_LUMA, AC_LUMA)
            }
            for (c in 1 until channels) {
                val p = planes[c]
                for (r in 0 until 8) for (k in 0 until 8) {
                    work[r * 8 + k] = if (sampling == 1) p[r][x + k] else
                        (p[r * 2][x + k * 2] + p[r * 2][x + k * 2 + 1] + p[r * 2 + 1][x + k * 2] + p[r * 2 + 1][x + k * 2 + 1]) / 4
                }
                encodeBlock(c, chromaSteps, DC_CHROMA, AC_CHROMA)
            }
            x += block
        }
        buffered = 0
    }

    private fun encodeBlock(component: Int, steps: FloatArray, dc: HuffmanTable, ac: HuffmanTable) {
        for (i in 0 until 8) transform(work, i * 8, 1)
        for (i in 0 until 8) transform(work, i, 8)
        for (i in 0 until 64) quantized[i] = (work[ZIGZAG[i]] * steps[i]).roundToInt()
        val difference = quantized[0] - lastDc[component]
        lastDc[component] = quantized[0]
        putValue(dc, 0, difference)
        var zeros = 0
        for (i in 1 until 64) {
            val v = quantized[i]
            if (v == 0) { zeros++; continue }
            while (zeros > 15) { putCode(ac, 0xf0); zeros -= 16 }
            putValue(ac, zeros shl 4, v)
            zeros = 0
        }
        if (zeros > 0) putCode(ac, 0)
    }

    private fun putValue(table: HuffmanTable, prefix: Int, value: Int) {
        val size = 32 - Integer.numberOfLeadingZeros(if (value < 0) -value else value)
        putCode(table, prefix or size)
        if (size > 0) putBits((if (value < 0) value - 1 else value) and ((1 shl size) - 1), size)
    }

    private fun putCode(table: HuffmanTable, symbol: Int) = putBits(table.codes[symbol], table.sizes[symbol])

    private fun putBits(value: Int, count: Int) {
        bits = (bits shl count) or value
        bitCount += count
        while (bitCount >= 8) {
            val b = (bits ushr (bitCount - 8)) and 255
            putRaw(b)
            if (b == 0xff) putRaw(0)
            bitCount -= 8
        }
        bits = bits and ((1 shl bitCount) - 1)
    }

    private fun putRaw(b: Int) {
        if (used == buffer.size) flush()
        buffer[used++] = b.toByte()
    }

    private fun flush() { out.write(buffer, 0, used); used = 0 }

    private fun marker(code: Int, vararg data: Int) {
        putRaw(0xff); putRaw(code)
        putRaw((data.size + 2) shr 8); putRaw((data.size + 2) and 255)
        data.forEach { putRaw(it) }
    }

    private fun writeHeaders(dpi: Int) {
        putRaw(0xff); putRaw(0xd8)
        marker(0xe0, 'J'.code, 'F'.code, 'I'.code, 'F'.code, 0, 1, 1, 1, dpi shr 8, dpi and 255, dpi shr 8, dpi and 255, 0, 0)
        marker(0xdb, 0, *IntArray(64) { lumaTable[ZIGZAG[it]] })
        if (channels == 3) marker(0xdb, 1, *IntArray(64) { chromaTable[ZIGZAG[it]] })
        val frame = mutableListOf(8, height shr 8, height and 255, width shr 8, width and 255, channels)
        for (c in 0 until channels) frame += listOf(c + 1, if (c == 0) sampling * 17 else 0x11, if (c == 0) 0 else 1)
        marker(0xc0, *frame.toIntArray())
        marker(0xc4, 0x00, *DC_LUMA.definition)
        marker(0xc4, 0x10, *AC_LUMA.definition)
        if (channels == 3) {
            marker(0xc4, 0x01, *DC_CHROMA.definition)
            marker(0xc4, 0x11, *AC_CHROMA.definition)
        }
        val scan = mutableListOf(channels)
        for (c in 0 until channels) scan += listOf(c + 1, if (c == 0) 0 else 0x11)
        marker(0xda, *(scan + listOf(0, 63, 0)).toIntArray())
    }

    /** The multipliers that undo the transform's own scaling and apply the quality table, in zigzag order. */
    private fun steps(table: IntArray) = FloatArray(64) { i ->
        val at = ZIGZAG[i]
        (1.0 / (table[at] * SCALE[at / 8] * SCALE[at % 8] * 8.0)).toFloat()
    }

    private class HuffmanTable(counts: String, symbols: IntArray) {
        val definition: IntArray = counts.split(' ').map { it.toInt() }.toIntArray() + symbols
        val codes = IntArray(256)
        val sizes = IntArray(256)

        init {
            var code = 0
            var at = 0
            for (length in 1..16) {
                repeat(definition[length - 1]) {
                    val symbol = symbols[at++]
                    codes[symbol] = code++
                    sizes[symbol] = length
                }
                code = code shl 1
            }
        }
    }

    companion object {
        private val ZIGZAG = intArrayOf(
            0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
            35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
        )

        // The example tables from Annex K of the JPEG standard.
        private val LUMA = intArrayOf(
            16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
            18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
        )
        private val CHROMA = IntArray(64) { 99 }.also {
            intArrayOf(17, 18, 24, 47).copyInto(it, 0); intArrayOf(18, 21, 26, 66).copyInto(it, 8)
            intArrayOf(24, 26, 56).copyInto(it, 16); intArrayOf(47, 66).copyInto(it, 24)
        }
        private val DC_SYMBOLS = IntArray(12) { it }
        private val DC_LUMA = HuffmanTable("0 1 5 1 1 1 1 1 1 0 0 0 0 0 0 0", DC_SYMBOLS)
        private val DC_CHROMA = HuffmanTable("0 3 1 1 1 1 1 1 1 1 1 0 0 0 0 0", DC_SYMBOLS)
        private val AC_LUMA = HuffmanTable("0 2 1 3 3 2 4 3 5 5 4 4 0 0 1 125", symbols(
            "01020300041105122131410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a3435363738393a434445464748494a" +
                "535455565758595a636465666768696a737475767778797a838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9ba" +
                "c2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9fa"))
        private val AC_CHROMA = HuffmanTable("0 2 1 2 4 4 3 4 7 5 4 4 0 1 2 119", symbols(
            "0001020311040521310612415107617113223281081442 91a1b1c109233352f0156272d10a162434e125f11718191a262728292a35363738393a434445464748494a" +
                "535455565758595a636465666768696a737475767778797a82838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9ba" +
                "c2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5e6e7e8e9eaf2f3f4f5f6f7f8f9fa"))

        private fun symbols(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16) }.toIntArray()

        private val SCALE = DoubleArray(8) { if (it == 0) 1.0 else cos(it * Math.PI / 16) * sqrt(2.0) }

        private fun scaled(table: IntArray, quality: Int): IntArray {
            val q = quality.coerceIn(1, 100)
            val factor = if (q < 50) 5000 / q else 200 - q * 2
            return IntArray(64) { ((table[it] * factor + 50) / 100).coerceIn(1, 255) }
        }

        /** One 8-point cosine transform after Arai, Agui and Nakajima; [SCALE] finishes the job. */
        private fun transform(d: FloatArray, at: Int, step: Int) {
            val i1 = at + step; val i2 = i1 + step; val i3 = i2 + step; val i4 = i3 + step
            val i5 = i4 + step; val i6 = i5 + step; val i7 = i6 + step
            val s0 = d[at] + d[i7]; val d0 = d[at] - d[i7]
            val s1 = d[i1] + d[i6]; val d1 = d[i1] - d[i6]
            val s2 = d[i2] + d[i5]; val d2 = d[i2] - d[i5]
            val s3 = d[i3] + d[i4]; val d3 = d[i3] - d[i4]
            val a = s0 + s3; val b = s0 - s3
            val c = s1 + s2; val e = s1 - s2
            d[at] = a + c
            d[i4] = a - c
            val z1 = (e + b) * 0.70710677f
            d[i2] = b + z1
            d[i6] = b - z1
            val t0 = d3 + d2; val t1 = d2 + d1; val t2 = d1 + d0
            val z5 = (t0 - t2) * 0.38268343f
            val z2 = 0.5411961f * t0 + z5
            val z4 = 1.306563f * t2 + z5
            val z3 = t1 * 0.70710677f
            val z11 = d0 + z3; val z13 = d0 - z3
            d[i5] = z13 + z2
            d[i3] = z13 - z2
            d[i1] = z11 + z4
            d[i7] = z11 - z4
        }
    }
}

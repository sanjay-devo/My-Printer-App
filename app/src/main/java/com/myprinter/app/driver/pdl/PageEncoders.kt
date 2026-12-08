package com.myprinter.app.driver.pdl

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * A page rendered for printing.
 * Mono pages: 1bpp, MSB first, 1 = black, rows of [bytesPerLine] bytes.
 * Gray pages: 8bpp, 0 = black, 255 = white, rows of [width] bytes.
 */
class RasterPage(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val gray: Boolean,
    val data: ByteArray
) {
    val bytesPerLine: Int = if (gray) width else (width + 7) / 8
}

/** PackBits (TIFF / PCL mode 2) compression of one row. */
internal fun packBits(src: ByteArray, off: Int, len: Int, out: ByteArrayOutputStream) {
    var i = 0
    while (i < len) {
        // run?
        var run = 1
        while (i + run < len && run < 128 && src[off + i + run] == src[off + i]) run++
        if (run >= 2) {
            out.write(257 - run)  // -(run-1)
            out.write(src[off + i].toInt())
            i += run
            continue
        }
        // literal
        var lit = 1
        while (i + lit < len && lit < 128) {
            if (i + lit + 1 < len && src[off + i + lit] == src[off + i + lit + 1]) break
            lit++
        }
        out.write(lit - 1)
        out.write(src, off + i, lit)
        i += lit
    }
}

/**
 * PCL 5 raster (monochrome) - understood by practically every HP LaserJet with PCL,
 * HP DeskJets (PCL3), Brother, Samsung/Xerox, Kyocera and Ricoh lasers.
 */
object PclEncoder {
    enum class Paper(val pclCode: Int) { LETTER(2), LEGAL(3), A4(26), A5(25), EXECUTIVE(1), B5(45) }

    fun encode(pages: Sequence<RasterPage>, paper: Paper, copies: Int, out: OutputStream) {
        val esc = "\u001b"
        fun w(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        w("$esc%-12345X@PJL JOB NAME=\"My Printer\"\r\n@PJL ENTER LANGUAGE=PCL\r\n")
        w("${esc}E")                          // reset
        w("$esc&l${paper.pclCode}A")          // page size
        w("$esc&l0O")                         // portrait
        w("$esc&l0E")                         // top margin 0
        w("$esc&l${copies.coerceIn(1, 99)}X") // copies
        var first = true
        for (p in pages) {
            require(!p.gray) { "PCL encoder expects 1bpp pages" }
            if (!first) w("\u000c")
            first = false
            w("$esc*t${p.dpi}R")              // resolution
            w("$esc&a0H$esc&a0V")             // cursor top-left of logical page
            w("$esc*p0X$esc*p0Y")
            w("$esc*r${p.width}S")            // raster width
            w("$esc*r${p.height}T")
            w("$esc*r1A")                     // start raster at cursor
            w("$esc*b2M")                     // compression: TIFF packbits
            val row = ByteArrayOutputStream(p.bytesPerLine + 16)
            for (y in 0 until p.height) {
                val off = y * p.bytesPerLine
                // trim trailing white
                var len = p.bytesPerLine
                while (len > 0 && p.data[off + len - 1].toInt() == 0) len--
                if (len == 0) { w("$esc*b0W"); continue }
                row.reset()
                packBits(p.data, off, len, row)
                w("$esc*b${row.size()}W")
                row.writeTo(out)
            }
            w("$esc*rC")                      // end raster
        }
        w("\u000c${esc}E")
        w("$esc%-12345X@PJL EOJ\r\n$esc%-12345X")
        out.flush()
    }
}

/** Minimal PostScript Level 2 (for PostScript-only printers). */
object PostScriptEncoder {
    fun encode(pages: Sequence<RasterPage>, pageWidthPt: Int, pageHeightPt: Int, copies: Int, out: OutputStream) {
        fun w(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        w("%!PS-Adobe-3.0\n%%Creator: My Printer\n%%BoundingBox: 0 0 $pageWidthPt $pageHeightPt\n%%EndComments\n")
        w("<< /PageSize [$pageWidthPt $pageHeightPt] /NumCopies ${copies.coerceAtLeast(1)} >> setpagedevice\n")
        val hex = "0123456789abcdef".toByteArray()
        for (p in pages) {
            require(!p.gray)
            val wPt = p.width * 72.0 / p.dpi
            val hPt = p.height * 72.0 / p.dpi
            w("gsave\n0 ${"%.2f".format(java.util.Locale.US, pageHeightPt - hPt)} translate\n")
            w("${"%.2f".format(java.util.Locale.US, wPt)} ${"%.2f".format(java.util.Locale.US, hPt)} scale\n")
            w("${p.width} ${p.height} true [${p.width} 0 0 -${p.height} 0 ${p.height}]\n")
            w("currentfile /ASCIIHexDecode filter imagemask\n")
            val line = ByteArray(80)
            var n = 0
            for (b in p.data) {
                val v = b.toInt() and 0xff
                line[n++] = hex[v shr 4]; line[n++] = hex[v and 15]
                if (n == 78) { line[n++] = '\n'.code.toByte(); out.write(line, 0, n); n = 0 }
            }
            if (n > 0) out.write(line, 0, n)
            w(">\ngrestore\nshowpage\n")
        }
        w("%%EOF\n\u0004")
        out.flush()
    }
}

/** ESC/POS raster (GS v 0) for USB / Bluetooth thermal receipt printers. */
object EscPosEncoder {
    fun encode(pages: Sequence<RasterPage>, out: OutputStream) {
        out.write(byteArrayOf(0x1b, 0x40)) // init
        for (p in pages) {
            require(!p.gray)
            val bpl = p.bytesPerLine
            // send in bands of 256 lines (some printers have small buffers)
            var y = 0
            while (y < p.height) {
                val h = minOf(256, p.height - y)
                out.write(byteArrayOf(0x1d, 0x76, 0x30, 0x00,
                    (bpl and 0xff).toByte(), (bpl shr 8).toByte(),
                    (h and 0xff).toByte(), (h shr 8).toByte()))
                out.write(p.data, y * bpl, h * bpl)
                y += h
            }
            out.write(byteArrayOf(0x1b, 0x64, 0x04))       // feed 4 lines
            out.write(byteArrayOf(0x1d, 0x56, 0x42, 0x00)) // partial cut (ignored if no cutter)
        }
        out.flush()
    }
}

/**
 * PWG Raster (IPP Everywhere / AirPrint-class printers), sgray_8.
 * Spec: PWG 5102.4.
 */
object PwgRasterEncoder {
    fun encode(pages: Sequence<RasterPage>, mediaName: String, copies: Int, out: OutputStream) {
        out.write("RaS2".toByteArray(Charsets.US_ASCII))
        for (p in pages) {
            require(p.gray) { "PWG encoder expects 8-bit gray pages" }
            out.write(header(p, mediaName, copies))
            writeLines(p, out)
        }
        out.flush()
    }

    private fun header(p: RasterPage, mediaName: String, copies: Int): ByteArray {
        // cups_page_header2_t layout as required by PWG 5102.4
        val h = java.nio.ByteBuffer.allocate(1796).order(java.nio.ByteOrder.BIG_ENDIAN)
        fun str(off: Int, s: String) {
            val b = s.toByteArray(Charsets.US_ASCII)
            for (i in b.indices) if (i < 63) h.put(off + i, b[i])
        }
        val wPt = (p.width * 72 + p.dpi / 2) / p.dpi
        val hPt = (p.height * 72 + p.dpi / 2) / p.dpi
        str(0, "PwgRaster")       // MediaClass
        h.putInt(276, p.dpi)      // HWResolution
        h.putInt(280, p.dpi)
        h.putInt(340, copies.coerceAtLeast(1)) // NumCopies
        h.putInt(352, wPt)        // PageSize
        h.putInt(356, hPt)
        h.putInt(372, p.width)    // cupsWidth
        h.putInt(376, p.height)   // cupsHeight
        h.putInt(384, 8)          // BitsPerColor
        h.putInt(388, 8)          // BitsPerPixel
        h.putInt(392, p.width)    // BytesPerLine
        h.putInt(396, 0)          // ColorOrder: chunky
        h.putInt(400, 18)         // ColorSpace: sGray
        h.putInt(420, 1)          // NumColors
        h.putInt(452, 0)          // TotalPageCount (unknown)
        h.putInt(456, 1)          // CrossFeedTransform
        h.putInt(460, 1)          // FeedTransform
        str(1732, mediaName)      // PageSizeName, e.g. iso_a4_210x297mm
        return h.array()
    }

    /** PWG/Apple raster line compression: line repeat + PackBits-like pixel runs. */
    private fun writeLines(p: RasterPage, out: OutputStream) {
        val w = p.width
        var y = 0
        val buf = ByteArrayOutputStream(w + 64)
        while (y < p.height) {
            var rep = 0
            while (y + rep + 1 < p.height && rep < 255 && rowsEqual(p.data, y * w, (y + rep + 1) * w, w)) rep++
            buf.reset()
            buf.write(rep)
            val off = y * w
            var x = 0
            while (x < w) {
                var run = 1
                while (x + run < w && run < 128 && p.data[off + x + run] == p.data[off + x]) run++
                if (run > 1) {
                    buf.write(run - 1)
                    buf.write(p.data[off + x].toInt())
                    x += run
                } else {
                    var lit = 1
                    while (x + lit < w && lit < 128 &&
                        !(x + lit + 1 < w && p.data[off + x + lit] == p.data[off + x + lit + 1])) lit++
                    if (lit == 1) {
                        buf.write(0); buf.write(p.data[off + x].toInt())
                    } else {
                        buf.write(257 - lit)
                        buf.write(p.data, off + x, lit)
                    }
                    x += lit
                }
            }
            buf.writeTo(out)
            y += rep + 1
        }
    }

    private fun rowsEqual(d: ByteArray, a: Int, b: Int, n: Int): Boolean {
        for (i in 0 until n) if (d[a + i] != d[b + i]) return false
        return true
    }
}

package com.myprinter.app.driver.zjs

/** Deterministic 1bpp test pages (1 = black), full page size, rows of ceil(w/8) bytes. */
object TestPages {

    class Page(val w: Int, val h: Int) {
        val bpl = (w + 7) / 8
        val data = ByteArray(bpl * h)
        fun set(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= w || y >= h) return
            val i = y * bpl + (x shr 3)
            data[i] = (data[i].toInt() or (0x80 ushr (x and 7))).toByte()
        }
        fun rect(x0: Int, y0: Int, x1: Int, y1: Int) {
            for (y in y0 until y1) for (x in x0 until x1) set(x, y)
        }
    }

    private class Lcg(var s: Long) {
        fun next(): Int { s = (s * 6364136223846793005L + 1442695040888963407L); return (s ushr 33).toInt() }
    }

    /** A "document": border, lines of glyph-like strokes, a halftoned gradient photo and diagonals. */
    fun document(w: Int, h: Int, seed: Long = 1): Page {
        val p = Page(w, h)
        val r = Lcg(seed)
        // border
        p.rect(200, 200, w - 200, 206); p.rect(200, h - 206, w - 200, h - 200)
        p.rect(200, 200, 206, h - 200); p.rect(w - 206, 200, w - 200, h - 200)
        // title bar
        p.rect(300, 300, w - 300, 420)
        // text lines
        var y = 520
        while (y < h / 2) {
            var x = 300
            while (x < w - 400) {
                val glyphs = 2 + r.next() % 9
                repeat(glyphs) {
                    val gw = 18 + r.next() % 22
                    val gh = 30 + r.next() % 20
                    // hollow-ish glyph
                    p.rect(x, y + 50 - gh, x + gw, y + 50 - gh + 5)
                    p.rect(x, y + 45, x + gw, y + 50)
                    p.rect(x, y + 50 - gh, x + 5, y + 50)
                    if (r.next() % 2 == 0) p.rect(x + gw - 5, y + 50 - gh, x + gw, y + 50)
                    x += gw + 8
                }
                x += 30
            }
            y += 80
        }
        // ordered-dither gradient "photo"
        val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
        val px0 = 400; val py0 = h / 2 + 100; val pw = w - 800; val ph = h / 4
        for (yy in 0 until ph) for (xx in 0 until pw) {
            val v = (xx * 16 / pw + yy * 16 / ph) / 2
            if (v > bayer[(yy and 3) * 4 + (xx and 3)]) p.set(px0 + xx, py0 + yy)
        }
        // diagonals
        for (i in 0 until minOf(w, h) - 800) {
            p.set(400 + i, h - 400 - i / 3); p.set(401 + i, h - 400 - i / 3)
        }
        return p
    }

    /** Random noise block: stresses the arithmetic coder and adaptive template. */
    fun noise(w: Int, h: Int, seed: Long = 7): Page {
        val p = Page(w, h)
        val r = Lcg(seed)
        for (y in h / 4 until h / 4 + 900) for (x in 300 until w - 300) if (r.next() % 3 == 0) p.set(x, y)
        // vertical stripes with period 12 (triggers ATMOVE)
        for (y in h / 2 until h / 2 + 1500) for (x in 300 until w - 300) if ((x / 6) % 2 == 0) p.set(x, y)
        return p
    }

    fun blank(w: Int, h: Int) = Page(w, h)

    fun solid(w: Int, h: Int): Page = Page(w, h).also { it.data.fill(0xff.toByte()) }

    fun pbm(pages: List<Page>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (p in pages) {
            out.write("P4\n${p.w} ${p.h}\n".toByteArray())
            out.write(p.data)
        }
        return out.toByteArray()
    }
}

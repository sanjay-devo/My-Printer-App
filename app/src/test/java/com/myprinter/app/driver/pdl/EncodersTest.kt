package com.myprinter.app.driver.pdl

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class EncodersTest {

    private fun unpack(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < src.size) {
            val n = src[i++].toInt()
            if (n >= 0) { out.write(src, i, n + 1); i += n + 1 }
            else if (n != -128) { repeat(1 - n) { out.write(src[i].toInt()) }; i++ }
        }
        return out.toByteArray()
    }

    @Test fun packBits_roundTrip() {
        val r = Random(42)
        repeat(500) {
            val len = r.nextInt(1, 700)
            val data = ByteArray(len) { if (r.nextInt(4) == 0) r.nextInt(256).toByte() else 0 }
            val out = ByteArrayOutputStream()
            packBits(data, 0, len, out)
            assertArrayEquals(data, unpack(out.toByteArray()))
        }
    }

    @Test fun pcl_structure() {
        val w = 64; val h = 10
        val data = ByteArray(w / 8 * h).also { it[0] = 0xff.toByte(); it[it.size - 1] = 0x0f }
        val out = ByteArrayOutputStream()
        PclEncoder.encode(sequenceOf(RasterPage(w, h, 600, false, data)), PclEncoder.Paper.A4, 2, out)
        val s = String(out.toByteArray(), Charsets.ISO_8859_1)
        assertTrue(s.startsWith("\u001b%-12345X@PJL"))
        assertTrue(s.contains("\u001b&l26A"))       // A4
        assertTrue(s.contains("\u001b&l2X"))        // copies
        assertTrue(s.contains("\u001b*t600R"))
        assertTrue(s.contains("\u001b*r1A"))
        assertTrue(s.contains("\u001b*rC"))
        assertEquals(h, Regex("\u001b\\*b\\d+W").findAll(s).count())
    }

    @Test fun escpos_raster_header() {
        val w = 384; val h = 300
        val out = ByteArrayOutputStream()
        EscPosEncoder.encode(sequenceOf(RasterPage(w, h, 203, false, ByteArray(w / 8 * h))), out)
        val b = out.toByteArray()
        assertEquals(0x1b, b[0].toInt()); assertEquals(0x40, b[1].toInt())
        assertEquals(0x1d, b[2].toInt()); assertEquals(0x76, b[3].toInt()); assertEquals(0x30, b[4].toInt())
        assertEquals(48, b[6].toInt())             // 384/8 bytes per line
        assertEquals(256, (b[8].toInt() and 0xff) or ((b[9].toInt() and 0xff) shl 8)) // first band
    }

    @Test fun pwg_header() {
        val w = 100; val h = 20
        val out = ByteArrayOutputStream()
        PwgRasterEncoder.encode(sequenceOf(RasterPage(w, h, 300, true, ByteArray(w * h) { 255.toByte() })), "iso_a4_210x297mm", 1, out)
        val b = out.toByteArray()
        assertEquals("RaS2", String(b, 0, 4))
        assertEquals("PwgRaster", String(b, 4, 9))
        val bb = java.nio.ByteBuffer.wrap(b, 4, 1796)
        assertEquals(300, bb.getInt(4 + 276)); assertEquals(w, bb.getInt(4 + 372)); assertEquals(h, bb.getInt(4 + 376))
        assertEquals(18, bb.getInt(4 + 400))
        // all-white page compresses to a few bytes
        assertTrue(b.size < 4 + 1796 + 40)
    }
}

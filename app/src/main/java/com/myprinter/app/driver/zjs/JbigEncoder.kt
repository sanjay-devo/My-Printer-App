package com.myprinter.app.driver.zjs

/**
 * Pure Kotlin JBIG (ITU-T T.82) encoder for a single bi-level plane at a single
 * resolution layer (D = 0), which is exactly what ZjStream printers such as the
 * HP LaserJet 1000 / 1005 / 1018 / 1020 expect.
 *
 * This is a faithful port of the encoder path of Markus Kuhn's JBIG-KIT
 * (jbig.c / jbig_ar.c, GPL-2.0-or-later) as shipped with foo2zjs, restricted to
 * the options foo2zjs uses. The output is byte-for-byte identical to foo2zjs,
 * which is verified by the unit tests.
 *
 * Bitmap format: 1 bit per pixel, MSB first, 1 = black, rows of ceil(w/8) bytes.
 */
class JbigEncoder(
    private val width: Int,
    private val height: Int,
    private val l0: Int = 128,
    mx: Int = 16,
    private val order: Int = ORDER_ILEAVE or ORDER_SMID,
    private var options: Int = OPT_DELAY_AT or OPT_LRLTWO or OPT_TPDON or OPT_TPBON or OPT_DPON
) {
    companion object {
        const val ORDER_HITOLO = 0x08
        const val ORDER_SEQ = 0x04
        const val ORDER_ILEAVE = 0x02
        const val ORDER_SMID = 0x01

        const val OPT_LRLTWO = 0x40
        const val OPT_VLENGTH = 0x20
        const val OPT_TPDON = 0x10
        const val OPT_TPBON = 0x08
        const val OPT_DPON = 0x04
        const val OPT_DPPRIV = 0x02
        const val OPT_DPLAST = 0x01
        const val OPT_DELAY_AT = 0x100
        const val OPT_SDRST = 0x200

        private const val MX_MAX = 127
        private const val TPB2CX = 0x195
        private const val TPB3CX = 0x0e5

        private const val MARKER_STUFF = 0x00
        private const val MARKER_SDNORM = 0x02
        private const val MARKER_SDRST = 0x03
        private const val MARKER_ATMOVE = 0x06
        private const val MARKER_ESC = 0xff

        private val LSZ = intArrayOf(
            0x5a1d, 0x2586, 0x1114, 0x080b, 0x03d8, 0x01da, 0x00e5, 0x006f,
            0x0036, 0x001a, 0x000d, 0x0006, 0x0003, 0x0001, 0x5a7f, 0x3f25,
            0x2cf2, 0x207c, 0x17b9, 0x1182, 0x0cef, 0x09a1, 0x072f, 0x055c,
            0x0406, 0x0303, 0x0240, 0x01b1, 0x0144, 0x00f5, 0x00b7, 0x008a,
            0x0068, 0x004e, 0x003b, 0x002c, 0x5ae1, 0x484c, 0x3a0d, 0x2ef1,
            0x261f, 0x1f33, 0x19a8, 0x1518, 0x1177, 0x0e74, 0x0bfb, 0x09f8,
            0x0861, 0x0706, 0x05cd, 0x04de, 0x040f, 0x0363, 0x02d4, 0x025c,
            0x01f8, 0x01a4, 0x0160, 0x0125, 0x00f6, 0x00cb, 0x00ab, 0x008f,
            0x5b12, 0x4d04, 0x412c, 0x37d8, 0x2fe8, 0x293c, 0x2379, 0x1edf,
            0x1aa9, 0x174e, 0x1424, 0x119c, 0x0f6b, 0x0d51, 0x0bb6, 0x0a40,
            0x5832, 0x4d1c, 0x438e, 0x3bdd, 0x34ee, 0x2eae, 0x299a, 0x2516,
            0x5570, 0x4ca9, 0x44d9, 0x3e22, 0x3824, 0x32b4, 0x2e17, 0x56a8,
            0x4f46, 0x47e5, 0x41cf, 0x3c3d, 0x375e, 0x5231, 0x4c0f, 0x4639,
            0x415e, 0x5627, 0x50e7, 0x4b85, 0x5597, 0x504f, 0x5a10, 0x5522,
            0x59eb
        )
        private val NMPS = intArrayOf(
            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 13, 15, 16,
            17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32,
            33, 34, 35, 9, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48,
            49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62, 63, 32,
            65, 66, 67, 68, 69, 70, 71, 72, 73, 74, 75, 76, 77, 78, 79, 48,
            81, 82, 83, 84, 85, 86, 87, 71, 89, 90, 91, 92, 93, 94, 86, 96,
            97, 98, 99, 100, 93, 102, 103, 104, 99, 106, 107, 103, 109, 107, 111, 109,
            111
        )
        private val NLPS = intArrayOf(
            129, 14, 16, 18, 20, 23, 25, 28, 30, 33, 35, 9, 10, 12, 143, 36,
            38, 39, 40, 42, 43, 45, 46, 48, 49, 51, 52, 54, 56, 57, 59, 60,
            62, 63, 32, 33, 165, 64, 65, 67, 68, 69, 70, 72, 73, 74, 75, 77,
            78, 79, 48, 50, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 61, 61,
            193, 80, 81, 82, 83, 84, 86, 87, 87, 72, 72, 74, 74, 75, 77, 77,
            208, 88, 89, 90, 91, 92, 93, 86, 216, 95, 96, 97, 99, 99, 93, 223,
            101, 102, 103, 104, 99, 105, 106, 107, 103, 233, 108, 109, 110, 111, 238, 112,
            240
        )
    }

    private var mx: Int = mx

    /** Growable byte buffer. */
    private class Buf(initial: Int = 4096) {
        var d = ByteArray(initial)
        var len = 0
        fun write(b: Int) {
            if (len == d.size) d = d.copyOf(d.size * 2)
            d[len++] = b.toByte()
        }
        fun last(): Int = d[len - 1].toInt() and 0xff
    }

    /** Arithmetic encoder state (jbg_arenc_state). */
    private val st = IntArray(4096)
    private var c = 0L
    private var a = 0L
    private var sc = 0
    private var ct = 0
    private var buffer = -1
    private lateinit var out: Buf

    private fun byteOut(b: Int) = out.write(b and 0xff)

    private fun arithInit(reuseSt: Boolean) {
        if (!reuseSt) st.fill(0)
        c = 0; a = 0x10000L; sc = 0; ct = 11; buffer = -1
    }

    private fun arithFlush() {
        val temp = (a - 1 + c) and 0xffff0000L
        c = if (temp < c) temp + 0x8000 else temp
        c = c shl ct
        if (c and 0xf8000000L != 0L) {
            if (buffer >= 0) {
                byteOut(buffer + 1)
                if (buffer + 1 == MARKER_ESC) byteOut(MARKER_STUFF)
            }
            if (c and 0x7fff800L != 0L) {
                while (sc > 0) { byteOut(0x00); sc-- }
            }
        } else {
            if (buffer >= 0) byteOut(buffer)
            while (sc > 0) { byteOut(0xff); byteOut(MARKER_STUFF); sc-- }
        }
        if (c and 0x7fff800L != 0L) {
            byteOut(((c shr 19) and 0xff).toInt())
            if (((c shr 19) and 0xff).toInt() == MARKER_ESC) byteOut(MARKER_STUFF)
            if (c and 0x7f800L != 0L) {
                byteOut(((c shr 11) and 0xff).toInt())
                if (((c shr 11) and 0xff).toInt() == MARKER_ESC) byteOut(MARKER_STUFF)
            }
        }
    }

    private fun arithEncode(cx: Int, pix: Int) {
        val s = st[cx]
        val ss = s and 0x7f
        val lsz = LSZ[ss].toLong()
        if ((((pix shl 7) xor s) and 0x80) != 0) {
            // LPS
            a -= lsz
            if (a >= lsz) {
                c += a
                a = lsz
            }
            st[cx] = (s and 0x80) xor NLPS[ss]
        } else {
            // MPS
            a -= lsz
            if (a and 0xffff8000L != 0L) return
            if (a < lsz) {
                c += a
                a = lsz
            }
            st[cx] = (s and 0x80) or NMPS[ss]
        }
        // renormalization
        do {
            a = a shl 1
            c = c shl 1
            --ct
            if (ct == 0) {
                val temp = c shr 19
                if (temp and 0xffffff00L != 0L) {
                    if (buffer >= 0) {
                        ++buffer
                        byteOut(buffer)
                        if (buffer == MARKER_ESC) byteOut(MARKER_STUFF)
                    }
                    while (sc > 0) { byteOut(0x00); sc-- }
                    buffer = (temp and 0xff).toInt()
                } else if (temp == 0xffL) {
                    ++sc
                } else {
                    if (buffer >= 0) byteOut(buffer)
                    while (sc > 0) { byteOut(0xff); byteOut(MARKER_STUFF); sc-- }
                    buffer = temp.toInt()
                }
                c = c and 0x7ffffL
                ct = 8
            }
        } while (a < 0x8000)
    }

    private fun removeZeros(b: Buf) {
        while (b.len > 0 && b.d[b.len - 1].toInt() == 0) b.len--
        if (b.len > 0 && b.last() == MARKER_ESC) b.write(MARKER_STUFF)
    }

    /**
     * Encodes [image] and returns the complete BIE (20 byte BIH followed by all SDEs).
     * Note: like jbig-kit, the padding bits of the final byte of each row are cleared in place.
     */
    fun encode(image: ByteArray): ByteArray {
        require(width > 0 && height > 0)
        val hbpl = (width + 7) / 8
        require(image.size >= hbpl * height) { "Bitmap too small" }

        // sanity checks from jbg_enc_out()
        if (mx > MX_MAX) mx = MX_MAX
        if (mx != 0 && mx < (if (options and OPT_LRLTWO != 0) 5 else 3)) mx = 0

        if (width and 7 != 0) {
            val mask = ((1 shl (8 - (width and 7))) - 1).inv()
            for (y in 0 until height) {
                val idx = y * hbpl + hbpl - 1
                image[idx] = (image[idx].toInt() and mask).toByte()
            }
        }

        val result = Buf(hbpl * height / 8 + 1024)
        // BIH
        result.write(0); result.write(0); result.write(1); result.write(0)
        for (v in intArrayOf(width, height, l0)) {
            result.write(v ushr 24); result.write(v ushr 16); result.write(v ushr 8); result.write(v)
        }
        result.write(mx); result.write(0)
        result.write(order and (ORDER_HITOLO or ORDER_SEQ or ORDER_ILEAVE or ORDER_SMID))
        result.write(options and 0x7f)

        val stripes = height / l0 + (if (height % l0 != 0) 1 else 0)
        var tx = 0
        val lrltwo = options and OPT_LRLTWO != 0

        for (stripe in 0 until stripes) {
            out = Buf(16384)
            val reset = stripe == 0 || (options and OPT_SDRST != 0)
            arithInit(!reset)

            var y = stripe * l0
            var hp = y * hbpl   // index into image
            val cnt = LongArray(mx + 1)
            var cAll = 0L
            if (stripe == 0) tx = 0
            var newTx = -1
            var atDetermined = mx == 0

            var ltpOld: Int
            if (reset) {
                ltpOld = 0
            } else {
                ltpOld = 1
                var p1 = hp - hbpl
                if (y > 1) {
                    var q1 = p1 - hbpl
                    while (p1 < hp) {
                        ltpOld = if (image[p1++] == image[q1++]) 1 else 0
                        if (ltpOld == 0) break
                    }
                } else {
                    while (p1 < hp) {
                        ltpOld = if (image[p1++].toInt() == 0) 1 else 0
                        if (ltpOld == 0) break
                    }
                }
            }

            var i = 0
            while (i < l0 && y < height) {
                // ATMOVE decision
                if (!atDetermined && cAll > 2048) {
                    var cmin = 0xffffffffL
                    var cmax = 0L
                    var tmax = 0
                    var t = if (lrltwo) 5 else 3
                    while (t <= mx) {
                        if (cnt[t] > cmax) cmax = cnt[t]
                        if (cnt[t] < cmin) cmin = cnt[t]
                        if (cnt[t] > cnt[tmax]) tmax = t
                        t++
                    }
                    val clmin = if (cnt[0] < cmin) cnt[0] else cmin
                    val clmax = if (cnt[0] > cmax) cnt[0] else cmax
                    val ctx = cnt[tx]
                    if (cAll - cmax < (cAll shr 3) &&
                        cmax - ctx > cAll - cmax &&
                        cmax - ctx > (cAll shr 4) &&
                        cmax - (cAll - ctx) > cAll - cmax &&
                        cmax - (cAll - ctx) > (cAll shr 4) &&
                        cmax - cmin > (cAll shr 2) &&
                        (tx != 0 || clmax - clmin > (cAll shr 3))
                    ) {
                        newTx = tmax
                        if (options and OPT_DELAY_AT == 0) {
                            throw UnsupportedOperationException("Only DELAY_AT mode is supported")
                        }
                    }
                    atDetermined = true
                }

                // typical prediction
                if (options and OPT_TPBON != 0) {
                    var ltp = 1
                    var p1 = hp
                    if (i > 0 || !reset) {
                        var q1 = hp - hbpl
                        while (q1 < hp) {
                            ltp = if (image[p1++] == image[q1++]) 1 else 0
                            if (ltp == 0) break
                        }
                    } else {
                        while (p1 < hp + hbpl) {
                            ltp = if (image[p1++].toInt() == 0) 1 else 0
                            if (ltp == 0) break
                        }
                    }
                    arithEncode(if (lrltwo) TPB2CX else TPB3CX, if (ltp == ltpOld) 1 else 0)
                    ltpOld = ltp
                    if (ltp != 0) {
                        hp += hbpl
                        i++; y++
                        continue
                    }
                }

                var lineH1 = 0L
                var lineH2 = 0L
                var lineH3 = 0L
                if (i > 0 || !reset) lineH2 = (image[hp - hbpl].toLong() and 0xff) shl 8
                if (i > 1 || !reset) lineH3 = (image[hp - hbpl - hbpl].toLong() and 0xff) shl 8

                var j = 0
                while (j < width) {
                    lineH1 = lineH1 or (image[hp].toLong() and 0xff)
                    if (j < hbpl * 8 - 8 && (i > 0 || !reset)) {
                        lineH2 = lineH2 or (image[hp - hbpl + 1].toLong() and 0xff)
                        if (i > 1 || !reset)
                            lineH3 = lineH3 or (image[hp - hbpl - hbpl + 1].toLong() and 0xff)
                    }
                    do {
                        lineH1 = lineH1 shl 1; lineH2 = lineH2 shl 1; lineH3 = lineH3 shl 1
                        if (lrltwo) {
                            if (tx != 0) {
                                var av: Int
                                if (tx > j) av = 0 else {
                                    val o = (j - tx).toLong() - (j.toLong() and 7L.inv())
                                    av = ((image[hp + (o shr 3).toInt()].toInt() and 0xff) shr (7 - (o and 7).toInt())) and 1
                                    av = av shl 4
                                }
                                arithEncode(
                                    (((lineH2 shr 10) and 0x3e0) or av.toLong() or ((lineH1 shr 9) and 0x00f)).toInt(),
                                    ((lineH1 shr 8) and 1).toInt()
                                )
                            } else {
                                arithEncode(
                                    (((lineH2 shr 10) and 0x3f0) or ((lineH1 shr 9) and 0x00f)).toInt(),
                                    ((lineH1 shr 8) and 1).toInt()
                                )
                            }
                            if (!atDetermined && j >= mx && j < width - 2) {
                                val p = if (lineH1 and 0x100 != 0L) 1 else 0
                                if ((if (lineH2 and 0x4000 != 0L) 1 else 0) == p) cnt[0]++
                                var t = 5
                                while (t <= mx && t <= j) {
                                    val o = (j - t).toLong() - (j.toLong() and 7L.inv())
                                    val av = ((image[hp + (o shr 3).toInt()].toInt() and 0xff) shr (7 - (o and 7).toInt())) and 1
                                    if (av == p) cnt[t]++
                                    t++
                                }
                                while (t <= mx) {
                                    if (p == 0) cnt[t]++
                                    t++
                                }
                                ++cAll
                            }
                        } else {
                            if (tx != 0) {
                                var av: Int
                                if (tx > j) av = 0 else {
                                    val o = (j - tx).toLong() - (j.toLong() and 7L.inv())
                                    av = ((image[hp + (o shr 3).toInt()].toInt() and 0xff) shr (7 - (o and 7).toInt())) and 1
                                    av = av shl 2
                                }
                                arithEncode(
                                    (((lineH3 shr 8) and 0x380) or ((lineH2 shr 12) and 0x078) or av.toLong() or
                                            ((lineH1 shr 9) and 0x003)).toInt(),
                                    ((lineH1 shr 8) and 1).toInt()
                                )
                            } else {
                                arithEncode(
                                    (((lineH3 shr 8) and 0x380) or ((lineH2 shr 12) and 0x07c) or
                                            ((lineH1 shr 9) and 0x003)).toInt(),
                                    ((lineH1 shr 8) and 1).toInt()
                                )
                            }
                            if (!atDetermined && j >= mx && j < width - 2) {
                                val p = if (lineH1 and 0x100 != 0L) 1 else 0
                                if ((if (lineH2 and 0x4000 != 0L) 1 else 0) == p) cnt[0]++
                                var t = 3
                                while (t <= mx && t <= j) {
                                    val o = (j - t).toLong() - (j.toLong() and 7L.inv())
                                    val av = ((image[hp + (o shr 3).toInt()].toInt() and 0xff) shr (7 - (o and 7).toInt())) and 1
                                    if (av == p) cnt[t]++
                                    t++
                                }
                                while (t <= mx) {
                                    if (p == 0) cnt[t]++
                                    t++
                                }
                                ++cAll
                            }
                        }
                    } while (++j and 7 != 0 && j < width)
                    hp++
                }
                i++; y++
            }

            arithFlush()
            removeZeros(out)
            out.write(MARKER_ESC)
            out.write(if (options and OPT_SDRST != 0) MARKER_SDRST else MARKER_SDNORM)
            if (options and OPT_SDRST != 0) tx = 0
            if (newTx != -1) {
                tx = newTx
                out.write(MARKER_ESC); out.write(MARKER_ATMOVE)
                out.write(0); out.write(0); out.write(0); out.write(0)
                out.write(tx); out.write(0)
            }
            for (k in 0 until out.len) result.write(out.d[k].toInt())
        }
        return result.d.copyOf(result.len)
    }
}

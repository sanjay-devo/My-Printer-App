package com.myprinter.app.driver.zjs

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * ZjStream (ZJS) job writer for host-based HP LaserJet printers.
 *
 * Port of foo2zjs.c (Rick Richardson, GPL-2.0-or-later) for monochrome PBM input:
 *  - [ZjsModel.HP1000_1005]  == foo2zjs -z0 -P  (HP LaserJet 1000 / 1005)
 *  - [ZjsModel.HP1018_1020]  == foo2zjs -z1 -P -L0 (HP LaserJet 1018 / 1020 / 1022)
 *
 * Output is byte-for-byte identical to foo2zjs for the same parameters (see unit tests).
 */
enum class ZjsModel { HP1000_1005, HP1018_1020 }

data class ZjsJobOptions(
    val model: ZjsModel = ZjsModel.HP1000_1005,
    val paper: ZjsPaper = ZjsPaper.A4,
    val resX: Int = 600,
    val resY: Int = 600,
    val copies: Int = 1,
    val mediaCode: Int = 1,      // DMMEDIA_STANDARD
    val sourceCode: Int = 7,     // DMBIN_AUTO
    val duplex: Int = 1,         // DMDUPLEX_OFF
    val density: Int = 3,
    val econoMode: Boolean = false,
    /** "%Y%m%d%H%M%S", only used by the 1018/1020 PJL header. */
    val dateTime: String? = null
)

/**
 * Page sizes with the exact pixel geometry and clipping used by foo2zjs-wrapper at 600x600 dpi.
 * clip = upper-left x, upper-left y, lower-right x, lower-right y (in 600 dpi pixels).
 */
enum class ZjsPaper(
    val code: Int,
    val widthPx: Int,
    val heightPx: Int,
    private val clipModel0: IntArray,
    private val clipModel1: IntArray
) {
    LETTER(1, 5100, 6600, intArrayOf(102, 102, 102, 106), intArrayOf(96, 96, 96, 96)),
    LEGAL(5, 5100, 8400, intArrayOf(102, 102, 102, 106), intArrayOf(96, 96, 96, 96)),
    EXECUTIVE(7, 4350, 6300, intArrayOf(103, 102, 103, 102), intArrayOf(96, 96, 96, 96)),
    A4(9, 4960, 7016, intArrayOf(112, 100, 112, 100), intArrayOf(96, 96, 96, 96)),
    A5(11, 3496, 4960, intArrayOf(100, 100, 100, 100), intArrayOf(96, 96, 96, 96)),
    B5(13, 4299, 6070, intArrayOf(103, 107, 103, 107), intArrayOf(96, 96, 96, 96));

    fun clip(model: ZjsModel): IntArray = if (model == ZjsModel.HP1000_1005) clipModel0 else clipModel1
}

/** Size of the printable bitmap the caller must render for one page. */
data class ZjsRasterSize(val width: Int, val height: Int, val bytesPerLine: Int)

class ZjsWriter(private val opt: ZjsJobOptions, private val out: OutputStream) {

    private companion object {
        const val ZJT_START_DOC = 0L
        const val ZJT_END_DOC = 1L
        const val ZJT_START_PAGE = 2L
        const val ZJT_END_PAGE = 3L
        const val ZJT_JBIG_BIH = 4L
        const val ZJT_JBIG_BID = 5L
        const val ZJT_END_JBIG = 6L
        const val ZJT_START_PLANE = 9L
        const val ZJT_END_PLANE = 10L

        const val ZJI_PAGECOUNT = 0
        const val ZJI_DMCOLLATE = 1
        const val ZJI_DMDUPLEX = 2
        const val ZJI_DMPAPER = 3
        const val ZJI_DMCOPIES = 4
        const val ZJI_DMDEFAULTSOURCE = 5
        const val ZJI_DMMEDIATYPE = 6
        const val ZJI_NBIE = 7
        const val ZJI_RESOLUTION_X = 8
        const val ZJI_RESOLUTION_Y = 9
        const val ZJI_OFFSET_X = 10
        const val ZJI_OFFSET_Y = 11
        const val ZJI_RASTER_X = 12
        const val ZJI_RASTER_Y = 13
        const val ZJI_QUANTITY = 15
        const val ZJI_VIDEO_BPP = 16
        const val ZJI_VIDEO_X = 17
        const val ZJI_VIDEO_Y = 18
        const val ZJI_PLANE = 20
        const val ZJI_ECONOMODE = 23
        const val ZJI_MINOLTA_CUSTOM_X = 0x8113
        const val ZJI_MINOLTA_CUSTOM_Y = 0x8114
        const val ZJI_MINOLTA_PAGE_NUMBER = 0x8110

        const val ITEM_UINT32_SIZE = 12
        const val EXTRA_PAD = 16
        const val BID_CHUNK = 65536
    }

    private val isModel0 = opt.model == ZjsModel.HP1000_1005
    private val resX = opt.resX
    private val bpp = if (isModel0) 1 else opt.resX / 600
    private val effResX = if (isModel0) opt.resX else 600
    private val clip = opt.paper.clip(opt.model)

    // foo2zjs pbm_pages(): leading edge clip only in multiples of 8 pixels
    private val upperLeftX = clip[0] and 7.inv()
    private val lowerRightX = clip[2] + (clip[0] and 7)
    private val upperLeftY = clip[1]
    private val lowerRightY = clip[3]
    private val logicalOffsetX = if (isModel0) clip[0] else 0   // LogicalClip 3 for -z0, -L0 for -z1
    private val logicalOffsetY = if (isModel0) clip[1] else 0
    private var pageNo = 0

    /** The bitmap the caller must render per page (already clipped to the printable area). */
    val rasterSize: ZjsRasterSize
        get() {
            val w = opt.paper.widthPx - upperLeftX - lowerRightX
            val h = opt.paper.heightPx - upperLeftY - lowerRightY
            val bpl = (w + 7) / 8
            val bpl16 = if (isModel0) bpl else (bpl + 15) and 15.inv()
            return ZjsRasterSize(w, h, bpl16)
        }

    /** Full page size in pixels (what a renderer would draw before clipping). */
    val fullPageWidth get() = opt.paper.widthPx
    val fullPageHeight get() = opt.paper.heightPx
    val clipLeft get() = upperLeftX
    val clipTop get() = upperLeftY

    /**
     * Clips a full-page 1bpp bitmap (fullPageWidth x fullPageHeight, rows of ceil(width/8) bytes)
     * to the printable raster, exactly like foo2zjs read_and_clip_image().
     */
    fun clipFullPage(full: ByteArray): ByteArray {
        val rawBpl = (fullPageWidth + 7) / 8
        val rs = rasterSize
        val bpl = (rs.width + 7) / 8
        val dst = ByteArray(rs.bytesPerLine * rs.height)
        val xByte = upperLeftX / 8
        for (y in 0 until rs.height) {
            System.arraycopy(full, (y + upperLeftY) * rawBpl + xByte, dst, y * rs.bytesPerLine, bpl)
        }
        return dst
    }

    private fun be32(v: Long) {
        out.write(((v ushr 24) and 0xff).toInt()); out.write(((v ushr 16) and 0xff).toInt())
        out.write(((v ushr 8) and 0xff).toInt()); out.write((v and 0xff).toInt())
    }

    private fun be16(v: Int) {
        out.write((v ushr 8) and 0xff); out.write(v and 0xff)
    }

    private fun chunk(type: Long, items: Long, size: Long, rsvd: Int = 0) {
        be32(16 + size); be32(type); be32(items); be16(rsvd)
        out.write(0x5a); out.write(0x5a)
    }

    private fun item(item: Int, value: Long) {
        be32(ITEM_UINT32_SIZE.toLong()); be16(item); out.write(1); out.write(0); be32(value)
    }

    private fun ascii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))

    fun startDoc() {
        if (!isModel0) {
            ascii("\u001b%-12345X@PJL JOB\n")
            ascii("@PJL SET JAMRECOVERY=OFF\n")
            ascii("@PJL SET DENSITY=${opt.density}\n")
            ascii("@PJL SET ECONOMODE=${if (opt.econoMode) "ON" else "OFF"}\n")
            ascii("@PJL SET RET=MEDIUM\n")
            ascii("@PJL INFO STATUS\n")
            ascii("@PJL USTATUS DEVICE = ON\n")
            ascii("@PJL USTATUS JOB = ON\n")
            ascii("@PJL USTATUS PAGE = ON\n")
            ascii("@PJL USTATUS TIMED = 30\n")
            val dt = opt.dateTime ?: java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US)
                .format(java.util.Date())
            ascii("@PJL SET JOBATTR=\"JobAttr4=$dt\"")
            out.write(0)
            ascii("\u001b%-12345X")
        }
        ascii("JZJZ")
        val nitems = if (isModel0) 4 else 3
        if (isModel0) chunk(ZJT_START_DOC, nitems.toLong(), (nitems * ITEM_UINT32_SIZE).toLong())
        else chunk(ZJT_START_DOC, nitems.toLong(), (nitems * ITEM_UINT32_SIZE).toLong(), 0x24)
        item(ZJI_DMCOLLATE, 0)
        item(ZJI_DMDUPLEX, (if (opt.duplex <= 3) opt.duplex else 1).toLong())
        item(ZJI_PAGECOUNT, 0)
        if (isModel0) item(ZJI_QUANTITY, 1)
    }

    /**
     * Writes one page. [bitmap] is 1bpp, MSB first, 1 = black, [rasterSize] geometry
     * (rows of rasterSize.bytesPerLine bytes). The array may be modified.
     */
    fun writePage(bitmap: ByteArray) {
        val rs = rasterSize
        val realWidth = rs.width
        val w = if (isModel0) rs.width else (rs.width + 127) and 127.inv()
        val h = rs.height
        val enc = JbigEncoder(w, h, l0 = 128, mx = if (isModel0) 16 else 0)
        val bie = enc.encode(bitmap)

        // start_page
        var nitems = 12
        if (logicalOffsetX != 0) nitems++
        if (logicalOffsetY != 0) nitems++
        if (isModel0) {
            nitems += 5
            chunk(ZJT_START_PAGE, nitems.toLong(), (nitems * ITEM_UINT32_SIZE).toLong())
        } else {
            nitems += 1
            chunk(ZJT_START_PAGE, nitems.toLong(), (nitems * ITEM_UINT32_SIZE).toLong(), 0x9c)
        }
        item(ZJI_ECONOMODE, if (opt.econoMode) 1 else 0)
        if (isModel0) item(22, 1)
        item(ZJI_VIDEO_X, (realWidth / bpp).toLong())
        item(ZJI_VIDEO_Y, h.toLong())
        item(ZJI_VIDEO_BPP, bpp.toLong())
        item(ZJI_RASTER_X, realWidth.toLong())
        item(ZJI_RASTER_Y, h.toLong())
        if (logicalOffsetX != 0) item(ZJI_OFFSET_X, logicalOffsetX.toLong())
        if (logicalOffsetY != 0) item(ZJI_OFFSET_Y, logicalOffsetY.toLong())
        if (isModel0) {
            item(ZJI_MINOLTA_CUSTOM_X, 0)
            item(ZJI_MINOLTA_CUSTOM_Y, 0)
        }
        item(ZJI_NBIE, 1)
        item(ZJI_RESOLUTION_X, effResX.toLong())
        item(ZJI_RESOLUTION_Y, opt.resY.toLong())
        item(ZJI_DMDEFAULTSOURCE, opt.sourceCode.toLong())
        item(ZJI_DMCOPIES, opt.copies.toLong())
        item(ZJI_DMPAPER, opt.paper.code.toLong())
        item(ZJI_DMMEDIATYPE, opt.mediaCode.toLong())
        pageNo++
        if (isModel0) item(ZJI_MINOLTA_PAGE_NUMBER, pageNo.toLong())

        // write_plane(0, ...) : -P means no START_PLANE
        chunk(ZJT_JBIG_BIH, 0, 20)
        out.write(bie, 0, 20)
        val dataLen = bie.size - 20
        var off = 20
        while (off < bie.size) {
            val len = minOf(BID_CHUNK, bie.size - off)
            val last = off + len >= bie.size
            val pad = if (last) EXTRA_PAD + 4 * ((len + 3) / 4) - len else 0
            chunk(ZJT_JBIG_BID, 0, (len + pad).toLong())
            out.write(bie, off, len)
            repeat(pad) { out.write(0) }
            off += len
        }
        if (dataLen == 0) error("There is no JBIG data")
        chunk(ZJT_END_JBIG, 0, 0)
        chunk(ZJT_END_PAGE, 0, 0)
    }

    fun endDoc() {
        chunk(ZJT_END_DOC, 0, 0)
        if (!isModel0) {
            ascii("\u001b%-12345X@PJL EOJ\n")
            ascii("\u001b%-12345X")
        }
        out.flush()
    }
}

/** Convenience: build a full job in memory. */
fun buildZjsJob(opt: ZjsJobOptions, pages: List<ByteArray>): ByteArray {
    val bos = ByteArrayOutputStream()
    val w = ZjsWriter(opt, bos)
    w.startDoc()
    pages.forEach { w.writePage(it) }
    w.endDoc()
    return bos.toByteArray()
}

package com.myprinter.app.driver.zjs

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * HP LaserJet 1005 driver verification.
 *
 * 1. The produced ZjStream must be byte-for-byte identical to the reference Linux
 *    driver foo2zjs (the driver CUPS uses for the HP 1005). Reference SHA-256 values were
 *    produced with `foo2zjs -r600x600 -g<page> -p<paper> -m1 -n1 -d1 -s7 -z0 -u.. -l.. -P`
 *    (exactly what foo2zjs-wrapper passes for the HP LaserJet 1005).
 * 2. When foo2zjs is installed on the machine running the tests, the output is also
 *    compared live against it.
 */
class ZjsDriverTest {

    private fun sha256(b: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun kotlinJob(opt: ZjsJobOptions, pages: List<TestPages.Page>): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        val w = ZjsWriter(opt, bos)
        w.startDoc()
        pages.forEach { w.writePage(w.clipFullPage(it.data.copyOf())) }
        w.endDoc()
        return bos.toByteArray()
    }

    private val foo2zjs: File? = listOfNotNull(System.getenv("FOO2ZJS"), "/usr/bin/foo2zjs", "/usr/local/bin/foo2zjs")
        .map { File(it) }.firstOrNull { it.canExecute() }

    private fun referenceJob(opt: ZjsJobOptions, pages: List<TestPages.Page>): ByteArray? {
        val bin = foo2zjs ?: return null
        // Debian's 2020 foo2zjs predates the upstream MX=0 fix for -z1; only compare -z1 live
        // against an upstream build passed in FOO2ZJS.
        if (opt.model == ZjsModel.HP1018_1020 && System.getenv("FOO2ZJS") == null) return null
        val c = opt.paper.clip(opt.model)
        val args = mutableListOf(
            bin.path, "-r600x600", "-g${opt.paper.widthPx}x${opt.paper.heightPx}",
            "-p${opt.paper.code}", "-m1", "-n${opt.copies}", "-d1", "-s7",
            "-z${if (opt.model == ZjsModel.HP1000_1005) 0 else 1}",
            "-u${c[0]}x${c[1]}", "-l${c[2]}x${c[3]}", "-T3", "-P"
        )
        if (opt.model == ZjsModel.HP1018_1020) args += "-L0"
        val p = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val input = TestPages.pbm(pages)
        val writer = Thread { p.outputStream.use { it.write(input) } }.also { it.start() }
        val out = p.inputStream.readBytes()
        writer.join()
        assertEquals(0, p.waitFor())
        return out
    }

    private fun pagesFor(paper: ZjsPaper) = listOf(
        TestPages.document(paper.widthPx, paper.heightPx),
        TestPages.noise(paper.widthPx, paper.heightPx),
        TestPages.blank(paper.widthPx, paper.heightPx),
        TestPages.solid(paper.widthPx, paper.heightPx)
    )

    /** Replaces the PJL timestamp so the 1018/1020 jobs can be compared. */
    private fun normalizeDate(b: ByteArray): ByteArray {
        val s = String(b, Charsets.ISO_8859_1)
        val i = s.indexOf("JobAttr4=")
        if (i < 0) return b
        val copy = b.copyOf()
        for (k in 0 until 14) copy[i + 9 + k] = '0'.code.toByte()
        return copy
    }

    private fun check(opt: ZjsJobOptions, expectedSha: String) {
        val pages = pagesFor(opt.paper)
        val ours = normalizeDate(kotlinJob(opt, pages))
        val ref = referenceJob(opt, pages)?.let { normalizeDate(it) }
        if (ref != null) {
            println("foo2zjs reference ${opt.model}/${opt.paper}: ${ref.size} bytes sha256=${sha256(ref)}")
            if (!ref.contentEquals(ours)) {
                File(System.getProperty("java.io.tmpdir"), "zjs_ref_${opt.model}_${opt.paper}.bin").writeBytes(ref)
                File(System.getProperty("java.io.tmpdir"), "zjs_ours_${opt.model}_${opt.paper}.bin").writeBytes(ours)
            }
            assertArrayEquals("Output differs from foo2zjs", ref, ours)
        }
        println("Kotlin driver ${opt.model}/${opt.paper}: ${ours.size} bytes sha256=${sha256(ours)}")
        assertEquals(expectedSha, sha256(ours))
    }

    @Test fun hp1005_A4_matchesFoo2zjs() =
        check(ZjsJobOptions(ZjsModel.HP1000_1005, ZjsPaper.A4), Expected.HP1005_A4)

    @Test fun hp1005_Letter_matchesFoo2zjs() =
        check(ZjsJobOptions(ZjsModel.HP1000_1005, ZjsPaper.LETTER), Expected.HP1005_LETTER)

    @Test fun hp1005_A5_matchesFoo2zjs() =
        check(ZjsJobOptions(ZjsModel.HP1000_1005, ZjsPaper.A5), Expected.HP1005_A5)

    @Test fun hp1020_A4_matchesFoo2zjs() =
        check(ZjsJobOptions(ZjsModel.HP1018_1020, ZjsPaper.A4, dateTime = "00000000000000"), Expected.HP1020_A4)

    @Test fun hp1005_twoCopies_matchesFoo2zjs() =
        check(ZjsJobOptions(ZjsModel.HP1000_1005, ZjsPaper.A4, copies = 2), Expected.HP1005_A4_2COPIES)

    @Test fun jobStructure_isValidZjs() {
        val opt = ZjsJobOptions(ZjsModel.HP1000_1005, ZjsPaper.A4)
        val job = kotlinJob(opt, listOf(TestPages.document(4960, 7016)))
        assertEquals("JZJZ", String(job, 0, 4, Charsets.US_ASCII))
        // walk all chunks: sizes must add up exactly and every chunk carries the 'ZZ' signature
        var pos = 4
        val types = mutableListOf<Int>()
        while (pos < job.size) {
            val size = java.nio.ByteBuffer.wrap(job, pos, 4).int
            val type = java.nio.ByteBuffer.wrap(job, pos + 4, 4).int
            assertEquals(0x5a.toByte(), job[pos + 14]); assertEquals(0x5a.toByte(), job[pos + 15])
            types += type
            pos += size
        }
        assertEquals(job.size, pos)
        assertEquals(0, types.first())                 // START_DOC
        assertEquals(2, types[1])                      // START_PAGE
        assertEquals(4, types[2])                      // JBIG_BIH
        assertTrue(types.contains(5))                  // JBIG_BID
        assertEquals(listOf(6, 3, 1), types.takeLast(3)) // END_JBIG, END_PAGE, END_DOC
    }

    @Test fun firmware_arm2hpdl_matchesReference() {
        // Synthetic ELF image (the real HP firmware is not redistributable)
        val img = ByteArray(4096) { (it * 31 + 7).toByte() }
        img[0] = 0x7f; img[1] = 'E'.code.toByte(); img[2] = 'L'.code.toByte(); img[3] = 'F'.code.toByte()
        val dl = HpFirmware.arm2hpdl(img)
        assertEquals(img.size + 17 + 12 + 4, dl.size)
        assertEquals(0xbe.toByte(), dl[0]); assertEquals(0xef.toByte(), dl[1])
        val ref = File("/usr/bin/arm2hpdl")
        if (ref.canExecute()) {
            val tmp = File.createTempFile("hpfw", ".img").apply { writeBytes(img); deleteOnExit() }
            val p = ProcessBuilder(ref.path, tmp.path).start()
            val out = p.inputStream.readBytes(); p.waitFor()
            assertArrayEquals(out, dl)
        }
        // real firmware, when available next to the tests
        val real = File(System.getProperty("user.home"), "hpfw/sihp1005.img")
        val realDl = File(System.getProperty("user.home"), "hpfw/sihp1005.dl")
        if (real.exists() && realDl.exists()) {
            assertArrayEquals(realDl.readBytes(), HpFirmware.arm2hpdl(real.readBytes()))
            println("Real sihp1005.img -> .dl conversion matches arm2hpdl")
        }
    }

    @Test fun hp1005_detection() {
        assertEquals("HP LaserJet 1005", HpFirmware.byUsbId(0x03f0, 0x1317)?.name)
        val m = HpFirmware.byDeviceId("MFG:Hewlett-Packard;MDL:hp LaserJet 1005 series;CMD:ZJS;DES:hp LaserJet 1005 series;")
        assertNotNull(m)
        assertEquals("sihp1005", m!!.firmwareName)
        assertTrue(!HpFirmware.firmwareLoaded("MFG:Hewlett-Packard;MDL:hp LaserJet 1005 series;CMD:ZJS;"))
        assertTrue(HpFirmware.firmwareLoaded("MFG:Hewlett-Packard;MDL:hp LaserJet 1005 series;CMD:ZJS;FWVER:20030220;"))
    }

    /**
     * End-to-end check with a real document rasterised by Ghostscript (set E2E_PBM to a
     * 600x600 dpi A4 PBM). Writes our ZjStream to E2E_PBM.kotlin.zjs and compares with foo2zjs.
     */
    @Test fun hp1005_realDocument_e2e() {
        val path = System.getenv("E2E_PBM") ?: return
        val raw = File(path).readBytes()
        var pos = 0
        fun token(): String {
            while (true) {
                while (raw[pos].toInt().toChar().isWhitespace()) pos++
                if (raw[pos] == '#'.code.toByte()) { while (raw[pos] != '\n'.code.toByte()) pos++ } else break
            }
            val st = pos
            while (!raw[pos].toInt().toChar().isWhitespace()) pos++
            return String(raw, st, pos - st)
        }
        assertEquals("P4", token())
        val w = token().toInt(); val h = token().toInt(); pos++
        val page = TestPages.Page(w, h)
        System.arraycopy(raw, pos, page.data, 0, page.data.size)
        val opt = ZjsJobOptions(ZjsModel.HP1000_1005, ZjsPaper.A4)
        val ours = kotlinJob(opt, listOf(page))
        File("$path.kotlin.zjs").writeBytes(ours)
        val ref = referenceJob(opt, listOf(page))
        if (ref != null) assertArrayEquals(ref, ours)
        println("E2E real document: ${ours.size} bytes sha256=${sha256(ours)}")
    }
}

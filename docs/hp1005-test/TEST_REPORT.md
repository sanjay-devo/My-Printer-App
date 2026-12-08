# HP LaserJet 1005 – driver test report (v1.0.1)

The HP LaserJet 1005 is a *host-based* printer: it only understands **ZjStream** (JBIG-compressed
bitmaps) and has no firmware in ROM. On Linux it is driven by **foo2zjs**; the app now contains a
Kotlin port of that driver (`app/src/main/java/com/myprinter/app/driver/zjs/`).

## Method
The same 1-bit 600×600 dpi page images were fed to
1. the reference driver `foo2zjs` with exactly the arguments `foo2zjs-wrapper` uses for the HP 1005
   (`-z0 -P -r600x600 -p9 -u112x100 -l112x100` for A4), and
2. the app's Kotlin `ZjsWriter`,

and the outputs were compared byte for byte. Reference: Debian `printer-driver-foo2zjs 20200505`
and OpenPrinting/foo2zjs built from source.

## Results (`./gradlew :app:testDebugUnitTest`) – 13 / 13 passed

| Test | Pages | Output | Result |
|---|---|---|---|
| HP 1005, A4 | document, noise + AT-move stripes, blank, solid black | 507,896 B | identical to foo2zjs ✅ |
| HP 1005, Letter | same 4 pages | 521,524 B | identical ✅ |
| HP 1005, A5 | same 4 pages | 335,156 B | identical ✅ |
| HP 1005, A4, 2 copies | same 4 pages | 507,896 B | identical ✅ |
| HP 1005, real test page (Ghostscript render of `testpage.ps`) | 1 | 106,176 B | identical ✅ sha256 `8176c84b…b407` |
| HP 1018/1020, A4 | 4 pages | 508,479 B | identical to upstream foo2zjs ✅ |
| Firmware `sihp1005.img → .dl` (arm2hpdl port) | – | 116,925 B | identical to `arm2hpdl` ✅ |
| ZjStream chunk structure / HP 1005 USB detection | – | – | ✅ |
| PCL, ESC/POS, PWG raster encoders | – | – | ✅ |

The produced stream was also decoded with an independent JBIG decoder (`jbgtopbm` from JBIG-KIT):
the decoded image is bit-identical to the input page. Decoded result:

![decoded HP 1005 test page](hp1005-testpage-decoded.png)

## Not covered here
These tests run on a computer, not on a physical HP 1005. Because the byte stream is identical to
the driver that CUPS sends to real HP 1005 printers, the printer will receive exactly the same data.
Please do one real print to confirm on your hardware (USB OTG cable, printer switched on, A4 paper).

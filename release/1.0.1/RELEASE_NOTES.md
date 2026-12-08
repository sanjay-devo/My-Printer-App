# My Printer 1.0.1

**APK:** `MyPrinter-1.0.1.apk` (signed, versionCode 2)
SHA-256: `dd56a58049be9480b56c53339a250679c841b1f806bf17fba2922e049c24150e`
Signing certificate SHA-256: `cb8f5f91d1304c9cc86e90395ac7e5496dee870fe69ae74f5e4d694067c69fb3`

## Fixed
- **USB printers could never be assigned.** The USB permission `PendingIntent` was created with
  `FLAG_IMMUTABLE`, so Android could not attach `EXTRA_PERMISSION_GRANTED` and the app always
  saw "permission denied". Now `FLAG_MUTABLE` on an explicit intent (safe on Android 14+).
- **Print button did nothing** for USB / Wi-Fi / Bluetooth. Real printing pipeline added.
- Manifest had no USB-host feature, Bluetooth, Wi-Fi or Internet permissions.
- Selected printer is now remembered across app restarts.
- Plugging in a USB printer opens the app and selects the printer automatically.
- PDF export renders PDF pages at 216 dpi instead of 72 dpi (sharp text).

## New: built-in drivers (no driver pack needed)
| Connection | How it prints |
|---|---|
| USB – **HP LaserJet 1000 / 1005 / 1018 / 1020** | Built-in ZjStream driver (Kotlin port of foo2zjs + JBIG-KIT). Firmware is uploaded to the printer automatically on every power-on. |
| USB – PCL printers (most HP/Brother/Samsung/Kyocera lasers, HP DeskJet) | PCL 5 raster, 600 dpi |
| USB – PostScript printers | PostScript Level 2 |
| USB / Bluetooth – thermal & receipt printers (58/80/110 mm) | ESC/POS raster |
| Wi-Fi – IPP Everywhere / AirPrint / Mopria printers | Driverless IPP: PDF, PWG raster, PCL or PostScript (whatever the printer advertises) |
| Wi-Fi – JetDirect (port 9100) | PCL / PostScript |
| Anything else | "System print" → Android print services (Mopria, HP Print Service Plugin, Canon, Epson…) |

Printer language is detected automatically from the IEEE-1284 device ID (USB) or the
printer's IPP attributes / mDNS TXT record (Wi-Fi).

## HP LaserJet 1005 notes
- Connect with a USB OTG cable. Switch the printer on, open My Printer → Printer → USB.
- First print downloads the HP firmware (`sihp1005.dl`, ~115 KB) once from the foo2zjs mirrors and caches it.
  After that it works offline. You can also import the firmware file manually.
- The firmware is HP's copyrighted code and is therefore not bundled in the APK.

## Verification
See `docs/hp1005-test/TEST_REPORT.md`: the HP 1005 output is byte-for-byte identical to the
Linux reference driver foo2zjs for A4, Letter, A5, multi-copy and a real Ghostscript-rendered test page.

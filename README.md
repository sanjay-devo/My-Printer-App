# My Printer

Android app to print photos and PDFs to **USB, Wi-Fi and Bluetooth printers without vendor driver packs**.

- **HP LaserJet 1000 / 1005 / 1018 / 1020** over USB OTG – built-in ZjStream driver with automatic firmware upload
- PCL / PostScript USB printers
- Wi-Fi printers via driverless IPP (IPP Everywhere, AirPrint, Mopria) or port 9100
- Bluetooth & USB thermal / receipt printers (ESC/POS)
- Fallback to Android print services ("System print")
- Save as PDF

**Download:** [`release/1.0.1/MyPrinter-1.0.1.apk`](release/1.0.1/MyPrinter-1.0.1.apk) – see [release notes](release/1.0.1/RELEASE_NOTES.md)
and the [HP 1005 test report](docs/hp1005-test/TEST_REPORT.md).

## Build
```
./gradlew assembleDebug           # debug build
./gradlew :app:testDebugUnitTest  # driver tests (compares with foo2zjs when installed)
```
Release signing reads `keystore.properties` (git-ignored) in the project root:
```
storeFile=myprinter-release.jks
storePassword=...
keyAlias=myprinter
keyPassword=...
```

## Licence note
The ZjStream / JBIG code is a port of foo2zjs (Rick Richardson) and JBIG-KIT (Markus Kuhn),
both GPL-2.0-or-later. HP printer firmware is downloaded at runtime and is not distributed with the app.

package com.myprinter.app

import com.myprinter.app.models.PrinterDestination

object PrinterUi {
    fun icon(d: PrinterDestination): Int = when (d) {
        is PrinterDestination.Pdf -> R.drawable.ic_document
        is PrinterDestination.SystemPrint -> R.drawable.ic_printer
        is PrinterDestination.Usb -> R.drawable.ic_usb
        is PrinterDestination.Wifi -> R.drawable.ic_wifi
        is PrinterDestination.Bluetooth -> R.drawable.ic_bluetooth
    }
}

package com.myprinter.app.models

import android.net.Uri
import android.os.Parcel
import android.os.Parcelable

data class PrintItem(
    val uri: Uri,
    val fileName: String,
    val fileType: FileType,
    val pageCount: Int,
    val widthPx: Int,
    val heightPx: Int,
    val orientation: Int,
    val dimensionsMm: Pair<Float, Float>? = null
) : Parcelable {
    constructor(parcel: Parcel) : this(
        parcel.readParcelable(Uri::class.java.classLoader)!!,
        parcel.readString()!!,
        FileType.values()[parcel.readInt()],
        parcel.readInt(),
        parcel.readInt(),
        parcel.readInt(),
        parcel.readInt(),
        null
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeParcelable(uri, flags)
        parcel.writeString(fileName)
        parcel.writeInt(fileType.ordinal)
        parcel.writeInt(pageCount)
        parcel.writeInt(widthPx)
        parcel.writeInt(heightPx)
        parcel.writeInt(orientation)
    }

    override fun describeContents(): Int = 0

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<PrintItem> {
            override fun createFromParcel(parcel: Parcel): PrintItem = PrintItem(parcel)
            override fun newArray(size: Int): Array<PrintItem?> = arrayOfNulls(size)
        }
    }
}

enum class FileType : Parcelable {
    IMAGE, PDF;

    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(ordinal)
    }

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<FileType> {
            override fun createFromParcel(parcel: Parcel): FileType = values()[parcel.readInt()]
            override fun newArray(size: Int): Array<FileType?> = arrayOfNulls(size)
        }
    }
}

data class PrintSettings(
    val paperSize: String = "A4",
    val quality: String = "Normal",
    val orientation: String = "Auto",
    val scaling: String = "Scale to fit",
    val position: String = "Center",
    val colorMode: String = "Color",
    val copies: Int = 1,
    val pageRange: String = "All"
) : Parcelable {
    constructor(parcel: Parcel) : this(
        parcel.readString()!!,
        parcel.readString()!!,
        parcel.readString()!!,
        parcel.readString()!!,
        parcel.readString()!!,
        parcel.readString()!!,
        parcel.readInt(),
        parcel.readString()!!
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(paperSize)
        parcel.writeString(quality)
        parcel.writeString(orientation)
        parcel.writeString(scaling)
        parcel.writeString(position)
        parcel.writeString(colorMode)
        parcel.writeInt(copies)
        parcel.writeString(pageRange)
    }

    override fun describeContents(): Int = 0

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<PrintSettings> {
            override fun createFromParcel(parcel: Parcel): PrintSettings = PrintSettings(parcel)
            override fun newArray(size: Int): Array<PrintSettings?> = arrayOfNulls(size)
        }
    }
}

sealed class PrinterDestination : Parcelable {

    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeString(PrinterManager.toJson(this).toString())
    }

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<PrinterDestination> {
            override fun createFromParcel(parcel: Parcel): PrinterDestination =
                PrinterManager.fromJson(org.json.JSONObject(parcel.readString() ?: "{}"))
            override fun newArray(size: Int): Array<PrinterDestination?> = arrayOfNulls(size)
        }
    }

    /** Save as PDF file. */
    data object Pdf : PrinterDestination()

    /** Android system print dialog (Mopria, HP Print Service Plugin, Canon/Epson plugins...). */
    data object SystemPrint : PrinterDestination()

    data class Usb(
        val deviceName: String,
        val manufacturerName: String?,
        val productName: String?,
        val vendorId: Int,
        val productId: Int,
        /** AUTO, ZJS, PCL, POSTSCRIPT, ESCPOS */
        val language: String = "AUTO",
        /** Thermal printers only: printable width in dots (384 = 58 mm, 576 = 80 mm). */
        val thermalWidthDots: Int = 576
    ) : PrinterDestination()

    data class Wifi(
        val name: String,
        val host: String,
        val port: Int,
        /** "ipp" (driverless IPP Everywhere / AirPrint / Mopria) or "raw" (JetDirect port 9100) */
        val protocol: String,
        val ippPath: String = "/ipp/print",
        /** raw only: PCL or POSTSCRIPT */
        val language: String = "PCL"
    ) : PrinterDestination()

    data class Bluetooth(
        val name: String,
        val address: String,
        /** 384 = 58 mm, 576 = 80 mm, 832 = 4 inch */
        val widthDots: Int = 384
    ) : PrinterDestination()

    val displayName: String
        get() = when (this) {
            is Pdf -> "Save as PDF"
            is SystemPrint -> "System print (Mopria / HP plugin)"
            is Usb -> productName ?: "USB Printer"
            is Wifi -> name
            is Bluetooth -> name
        }
}

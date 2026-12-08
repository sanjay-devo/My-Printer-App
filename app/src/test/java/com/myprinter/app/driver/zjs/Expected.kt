package com.myprinter.app.driver.zjs

/**
 * SHA-256 of the foo2zjs reference output (OpenPrinting/foo2zjs, built from source,
 * and Debian printer-driver-foo2zjs 20200505 for the HP 1005 jobs) for the
 * deterministic test pages in [TestPages]. The Kotlin driver must reproduce them exactly.
 */
object Expected {
    const val HP1005_A4 = "ed2f7b665af5191e9295f3ec6b6c4779795fa847c6801ec0391d44fa7edb696a"
    const val HP1005_LETTER = "e84461f2031bbbb65bf0a6c28beefc71ccb6e935a766bea31732683e2dced753"
    const val HP1005_A5 = "598f9f1989276e6a8b2844dcf17b38f8b72227e06470dec538d7d11e029ea3a3"
    const val HP1020_A4 = "3e75673354e828c5e26dc936ccf56d80e7abe067f4cb014fa22ffc7b9ea14f1f"
    const val HP1005_A4_2COPIES = "a5c2ec7c84836d0b8f4613d05763bfd9da7b6375fc79e2fb556ac48d1785faa3"
}

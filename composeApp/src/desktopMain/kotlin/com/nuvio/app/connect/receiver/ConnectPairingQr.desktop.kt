package com.nuvio.app.connect.receiver

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.awt.image.BufferedImage

internal actual fun connectPairingQrBitmap(payload: String): ImageBitmap? = runCatching {
    val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 37, 37)
    val image = BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
        image.setRGB(x, y, if (matrix[x, y]) 0x000000 else 0xFFFFFF)
    }
    image.toComposeImageBitmap()
}.getOrNull()

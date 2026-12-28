package com.nuvio.app.connect.receiver

import androidx.compose.ui.graphics.ImageBitmap

/** A QR is rendered only on platforms with a bundled local encoder. */
internal expect fun connectPairingQrBitmap(payload: String): ImageBitmap?

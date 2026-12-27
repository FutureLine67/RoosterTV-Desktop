package com.nuvio.app.connect

actual object ConnectCastPlatform {
    actual fun isAvailable(): Boolean = false
    actual fun castOrOpenChooser(request: ConnectCastRequest): Boolean = false
    actual fun disconnect() {}
}

actual object ConnectAirPlayPlatform {
    actual fun isAvailable(): Boolean = false
    actual fun present(title: String): Boolean = false
}

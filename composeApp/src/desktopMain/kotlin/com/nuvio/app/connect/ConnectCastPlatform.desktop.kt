package com.nuvio.app.connect

actual object ConnectCastPlatform {
    actual fun isAvailable(): Boolean = NativeCastProcess.isAvailable()
    actual fun castOrOpenChooser(request: ConnectCastRequest): Boolean = DesktopNativeCast.open("cast", request)
    actual fun disconnect() = DesktopNativeCast.disconnect()
}

actual object ConnectAirPlayPlatform {
    actual fun isAvailable(): Boolean = NativeCastProcess.isAvailable()
    actual fun present(title: String): Boolean {
        val playback = ConnectPlaybackBridge.snapshot()
        val request = try {
            ConnectMediaRules.castRequest(
                ConnectPlaybackBridge.mediaSource(), title,
                playback.content?.kind == "live", playback.positionMs,
            )
        } catch (error: ConnectApiException) {
            com.nuvio.app.core.ui.NuvioToastController.show(error.message)
            return false
        }
        return DesktopNativeCast.open("airplay", request)
    }
}

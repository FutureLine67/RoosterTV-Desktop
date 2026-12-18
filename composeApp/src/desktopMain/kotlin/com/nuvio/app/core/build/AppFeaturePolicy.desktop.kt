package com.nuvio.app.core.build

private val isWindowsDesktop = System.getProperty("os.name")
    ?.startsWith("Windows", ignoreCase = true)
    ?: false

actual object AppFeaturePolicy {
    actual val sourceLibraryOnly: Boolean = MAC_APP_STORE
    actual val pluginsEnabled: Boolean = !MAC_APP_STORE
    actual val downloadsEnabled: Boolean = true
    actual val notificationsEnabled: Boolean = false
    actual val supportersContributorsPageEnabled: Boolean = true
    actual val donationActionsEnabled: Boolean = !MAC_APP_STORE
    actual val donationProgressEnabled: Boolean = false
    actual val accountDeletionEnabled: Boolean = false
    actual val personalMediaAddonCopyEnabled: Boolean = false
    actual val p2pEnabled: Boolean = !MAC_APP_STORE
    actual val usenetEnabled: Boolean = !MAC_APP_STORE
    actual val externalPlayerSupported: Boolean = true
    actual val trailerPlaybackMode: TrailerPlaybackMode = TrailerPlaybackMode.IN_APP
    actual val youTubeTrailerPlaybackEnabled: Boolean = !MAC_APP_STORE
    actual val heroTrailerPlaybackSupported: Boolean = !MAC_APP_STORE
    actual val inAppUpdaterEnabled: Boolean = !MAC_APP_STORE
    actual val imdbRatingLogoEnabled: Boolean = true
    actual val mediaPlaybackForegroundServiceEnabled: Boolean = false
    actual val downloadForegroundServiceEnabled: Boolean = false
    actual val customServerConnectionsEnabled: Boolean = false
}

package com.nuvio.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.nuvio.app.core.storage.DesktopCache
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerControlsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val OPENING_FILE = "rooster-tv-opening.mp4"

// Keep the application mounted and loading while the native player owns the overlay.
@Composable
internal fun RoosterOpening() {
    var visible by remember { mutableStateOf(true) }
    if (!visible) return
    var source by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        delay(6000)
        visible = false
    }
    LaunchedEffect(Unit) {
        source = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = checkNotNull(DesktopCache::class.java.getResourceAsStream("/brand/$OPENING_FILE"))
                    .use { it.readBytes() }
                DesktopCache.installVersionedFiles("opening", mapOf(OPENING_FILE to bytes))
                    .resolve(OPENING_FILE).toUri().toASCIIString()
            }.getOrNull()
        }
        if (source == null) visible = false
    }
    Box(Modifier.fillMaxSize().background(Color.Black).nuvioConsumePointerEvents()) {
        source?.let { url ->
            PlatformPlayerSurface(
                sourceUrl = url,
                modifier = Modifier.fillMaxSize(),
                playerControlsState = PlayerControlsState(controlsVisible = false, inlinePreview = true),
                onControllerReady = {},
                onSnapshot = { if (it.isEnded) visible = false },
                onError = { if (it != null) visible = false },
            )
        }
    }
}

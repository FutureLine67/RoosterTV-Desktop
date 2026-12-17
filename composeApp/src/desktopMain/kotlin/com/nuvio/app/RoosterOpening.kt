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
            if (System.getProperty("os.name").startsWith("Linux")) {
                LinuxOpening(url) { visible = false }
            } else PlatformPlayerSurface(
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

// Keep the short-lived X11 video output isolated. In-process libmpv can
// terminate the JVM if its child window disappears during Compose teardown.
@Composable
private fun LinuxOpening(url: String, finished: () -> Unit) {
    val canvas = remember { java.awt.Canvas().apply { background = java.awt.Color.BLACK } }
    androidx.compose.ui.awt.SwingPanel(
        factory = { javax.swing.JPanel(java.awt.BorderLayout()).apply { add(canvas) } },
        modifier = Modifier.fillMaxSize(),
        background = Color.Black,
    )
    LaunchedEffect(url) {
        try {
            while (!canvas.isShowing || canvas.width == 0) delay(20)
            val window = com.sun.jna.Native.getComponentID(canvas)
            val player = ProcessBuilder(
                "/usr/bin/mpv", "--no-config", "--no-input-default-bindings", "--no-osc",
                "--no-terminal", "--wid=$window", "--", url,
            ).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try {
                while (player.isAlive) delay(40)
            } finally {
                if (player.isAlive) player.destroyForcibly()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Failure to open an optional intro must never block sign-in.
        }
        finished()
    }
}

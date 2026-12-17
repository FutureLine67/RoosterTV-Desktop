package com.nuvio.app.features.player.desktop

import com.nuvio.app.core.storage.DesktopStorage

/**
 * Persists desktop window mode/geometry across launches:
 * - whether the app was last closed in fullscreen mode
 * - the last windowed (non-fullscreen) position and size
 *
 * This is intentionally a global (non profile-scoped) preference: it reflects
 * the state of the OS window itself rather than per-user app data.
 */
internal data class DesktopWindowGeometry(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    // A window caught mid-transition (fullscreen toggle, monitor change) can report
    // a sliver such as 1x38. Restoring that leaves an invisible window (#1116).
    val hasUsableSize: Boolean
        get() = width >= MinUsableSize && height >= MinUsableSize

    companion object {
        const val MinUsableSize = 200f
    }
}

// A saved window can still have its center on-screen while its entire sidebar is off-screen.
internal fun DesktopWindowGeometry.fitToDisplay(displays: List<java.awt.Rectangle>): DesktopWindowGeometry? {
    val display = displays.firstOrNull {
        it.contains((x + width / 2).toDouble(), (y + height / 2).toDouble())
    } ?: return null
    val fittedWidth = width.coerceAtMost(display.width.toFloat())
    val fittedHeight = height.coerceAtMost(display.height.toFloat())
    return copy(
        x = x.coerceIn(display.x.toFloat(), display.x + display.width - fittedWidth),
        y = y.coerceIn(display.y.toFloat(), display.y + display.height - fittedHeight),
        width = fittedWidth, height = fittedHeight,
    ).takeIf { it.hasUsableSize }
}

internal object DesktopWindowModeStorage {
    private const val WasFullscreenKey = "was_fullscreen"
    private const val WasMaximizedKey = "was_maximized"
    private const val WindowXKey = "window_x"
    private const val WindowYKey = "window_y"
    private const val WindowWidthKey = "window_width"
    private const val WindowHeightKey = "window_height"
    private val store = DesktopStorage.store("nuvio_window_state")

    fun loadWasFullscreen(): Boolean =
        store.getBoolean(WasFullscreenKey) ?: false

    fun saveWasFullscreen(fullscreen: Boolean) {
        store.putBoolean(WasFullscreenKey, fullscreen)
    }

    fun loadWasMaximized(): Boolean? =
        store.getBoolean(WasMaximizedKey)

    fun saveWasMaximized(maximized: Boolean) {
        store.putBoolean(WasMaximizedKey, maximized)
    }

    fun loadWindowedGeometry(): DesktopWindowGeometry? {
        val x = store.getFloat(WindowXKey) ?: return null
        val y = store.getFloat(WindowYKey) ?: return null
        val width = store.getFloat(WindowWidthKey) ?: return null
        val height = store.getFloat(WindowHeightKey) ?: return null
        val geometry = DesktopWindowGeometry(x = x, y = y, width = width, height = height)
        if (!geometry.hasUsableSize) return null
        return runCatching {
            val displays = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { device ->
                val configuration = device.defaultConfiguration
                val bounds = java.awt.Rectangle(configuration.bounds)
                val insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(configuration)
                bounds.x += insets.left
                bounds.y += insets.top
                bounds.width -= insets.left + insets.right
                bounds.height -= insets.top + insets.bottom
                bounds
            }
            geometry.fitToDisplay(displays)
        }.getOrDefault(geometry)
    }

    fun saveWindowedGeometry(geometry: DesktopWindowGeometry) {
        if (!geometry.hasUsableSize) return
        store.putFloat(WindowXKey, geometry.x)
        store.putFloat(WindowYKey, geometry.y)
        store.putFloat(WindowWidthKey, geometry.width)
        store.putFloat(WindowHeightKey, geometry.height)
    }
}

package com.nuvio.app.features.player.desktop

import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WindowRestoreBoundsTest {
    @Test
    fun keepsTheWholeRailAndTitleBarVisibleOnTheSavedMonitor() {
        val displays = listOf(Rectangle(-1600, 0, 1600, 860), Rectangle(0, 0, 1920, 1032))
        val saved = DesktopWindowGeometry(-101f, 20f, 1920f, 1080f)
        assertEquals(DesktopWindowGeometry(0f, 0f, 1920f, 1032f), saved.fitToDisplay(displays))
        val second = DesktopWindowGeometry(-1580f, 20f, 1200f, 700f)
        assertEquals(second, second.fitToDisplay(displays))
        assertNull(second.fitToDisplay(displays.drop(1)))
    }
}

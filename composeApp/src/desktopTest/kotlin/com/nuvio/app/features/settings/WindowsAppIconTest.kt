package com.nuvio.app.features.settings

import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowsAppIconTest {
    @Test
    fun everyWindowsIconUsesRoosterArtworkForTaskbarAndExplorerSizes() {
        val packagedArtwork = javaClass.getResourceAsStream("/icons/rooster-app-icon-transparent.ico")!!.use { it.readBytes() }
        for (icon in AppIconOption.entries) {
            val shortcutArtwork = javaClass.getResourceAsStream("/${icon.desktopIconPath}.ico")!!.use { it.readBytes() }
            assertContentEquals(packagedArtwork, shortcutArtwork, icon.key)
            val frames = icon.windowIcons(DesktopHostOs.WINDOWS)
            assertEquals(listOf(16, 24, 32, 48, 64, 128, 256), frames.map { it.width })
            for (frame in frames) {
                val size = frame.width
                val label = "${icon.key} ${size}px"
                assertEquals(size, frame.height, label)
                assertEquals(255, frame.getRGB(0, 0) ushr 24, label)
                assertTrue((0 until size).any { frame.getRGB(it, size / 2) ushr 24 >= 200 }, label)
            }
        }
    }

    @Test
    fun onlyExistingShortcutsWithThePreviousArtworkAreRefreshed() {
        val icon = AppIconOption.ORIGINAL
        val root = Files.createTempDirectory("shortcut-icons")
        try {
            val file = root.resolve("${icon.desktopIconPath}.ico")
            WindowsAppShortcutIconUpdater.replaceLegacyIcon(icon, root)
            assertFalse(Files.exists(file))
            Files.createDirectories(file.parent)
            val legacy = ByteArray(22) + javaClass.getResourceAsStream("/${icon.desktopIconPath}.png")!!.use { it.readBytes() }
            val custom = legacy.copyOf().apply { this[lastIndex] = 1 }
            Files.write(file, custom)
            WindowsAppShortcutIconUpdater.replaceLegacyIcon(icon, root)
            assertContentEquals(custom, Files.readAllBytes(file))
            Files.write(file, legacy)
            WindowsAppShortcutIconUpdater.replaceLegacyIcon(icon, root)
            val expected = javaClass.getResourceAsStream("/${icon.desktopIconPath}.ico")!!.use { it.readBytes() }
            assertContentEquals(expected, Files.readAllBytes(file))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun otherDesktopsKeepTheirExistingPng() {
        val artwork = javaClass.getResourceAsStream("/icons/rooster-app-icon-transparent.png")!!.use {
            javax.imageio.ImageIO.read(it)
        }
        for (os in listOf(DesktopHostOs.MACOS, DesktopHostOs.LINUX)) {
            val frame = AppIconOption.ORIGINAL.windowIcons(os).single()
            assertEquals(artwork.width, frame.width)
            assertEquals(artwork.height, frame.height)
            assertContentEquals(
                artwork.getRGB(0, 0, artwork.width, artwork.height, null, 0, artwork.width),
                frame.getRGB(0, 0, frame.width, frame.height, null, 0, frame.width),
            )
        }
    }
}

package com.nuvio.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.features.settings.AppIconOption
import org.junit.Rule
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LaunchAnimationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun visibleWindowFinishesTheIntroWithoutTakingFocus() {
        val window = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
                currentState = Lifecycle.State.STARTED
            }
        }
        val completions = AtomicInteger()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides window,
                LocalLaunchIcon provides AppIconOption.ARCTIC_BLUE,
            ) {
                LaunchAnimation { completions.incrementAndGet() }
            }
        }
        val logo = compose.onNodeWithContentDescription("Rooster TV")
        fun pixels() = logo.captureToImage().let { image ->
            IntArray(image.width * image.height).also { image.readPixels(it) }
        }
        val first = pixels()
        compose.mainClock.advanceTimeBy(1_500)
        val crow = pixels()
        assertFalse(first.contentEquals(crow), "The launch logo should animate")
        compose.mainClock.advanceTimeBy(48)
        assertFalse(crow.contentEquals(pixels()), "The crow should advance within 48 ms at 30 fps")
        assertEquals(0, completions.get())
        compose.mainClock.advanceTimeBy(1_600)
        assertEquals(1, completions.get())
        assertTrue(first.contentEquals(pixels()), "The animation should settle on the logo")
        compose.runOnIdle { window.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle { assertEquals(1, completions.get()) }
    }
}

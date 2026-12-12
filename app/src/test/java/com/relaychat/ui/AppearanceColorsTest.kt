package com.relaychat.ui

import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class AppearanceColorsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun colorsAreOptInAndBothPreferencesSurviveReopening() = runBlocking {
        val state = ChatAppearanceState(context)
        assertFalse(state.value.wallpaperColors)
        assertFalse(state.value.trueBlack)
        val selected = state.value.copy(wallpaperColors = true, trueBlack = true)
        state.save(selected, null)
        assertEquals(selected, ChatAppearanceState(context).value)
    }

    @Test
    fun wallpaperFollowsThemeAndTrueBlackPreservesDarkForegroundsAndAccents() {
        val light = relayColorScheme(context, dark = false, wallpaperColors = true, trueBlack = true)
        assertEquals(dynamicLightColorScheme(context).background, light.background)
        val dark = dynamicDarkColorScheme(context)
        val oled = relayColorScheme(context, dark = true, wallpaperColors = true, trueBlack = true)
        assertEquals(dark.primary, oled.primary)
        if (dark.onBackground.luminance() >= 0.175f) assertEquals(dark.onBackground, oled.onBackground)
        assertEquals(dark.surfaceContainerHigh, oled.surfaceContainerHigh)
        assertEquals(Color.Black, oled.background)
        assertEquals(Color.Black, oled.surface)
        assertTrue((oled.onSurface.luminance() + 0.05f) / 0.05f >= 4.5f)
        assertTrue((oled.onBackground.luminance() + 0.05f) / 0.05f >= 4.5f)
    }

    @Test
    fun trueBlackKeepsReadableForegroundsAndReplacesDarkOnes() {
        val palette = dynamicDarkColorScheme(context)
        val readable = Color(0xFFEEEEEE)
        val adjusted = palette.copy(onBackground = readable, onSurface = Color.Black).onBlackBackground()
        assertEquals(readable, adjusted.onBackground)
        assertTrue((adjusted.onSurface.luminance() + 0.05f) / 0.05f >= 4.5f)
    }

    @Test
    @Config(sdk = [28])
    fun olderAndroidFallsBackToTheAppPaletteAndStillSupportsTrueBlack() {
        val base = relayColorScheme(context, dark = true, wallpaperColors = false, trueBlack = false)
        assertSame(base, relayColorScheme(context, dark = true, wallpaperColors = true, trueBlack = false))
        val oled = relayColorScheme(context, dark = true, wallpaperColors = true, trueBlack = true)
        assertEquals(Color.Black, oled.background)
        assertEquals(base.onBackground, oled.onBackground)
    }
}

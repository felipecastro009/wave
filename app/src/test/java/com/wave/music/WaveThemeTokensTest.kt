package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveThemeTokensTest {
    @Test fun neutralTonesForResolvesWithoutMutatingGlobalFlags() {
        val originalLight = isAppLightTheme
        val originalHighContrast = isHighContrast
        val originalDynamic = dynamicColorsActive

        val dark = neutralTonesFor(light = false, highContrast = false)
        val light = neutralTonesFor(light = true, highContrast = false)
        val darkHc = neutralTonesFor(light = false, highContrast = true)
        val lightHc = neutralTonesFor(light = true, highContrast = true)

        assertEquals(NeutralDark, dark)
        assertEquals(NeutralLight, light)
        assertEquals(highContrastTones(NeutralDark), darkHc)
        assertEquals(highContrastTones(NeutralLight), lightHc)

        assertEquals(originalLight, isAppLightTheme)
        assertEquals(originalHighContrast, isHighContrast)
        assertEquals(originalDynamic, dynamicColorsActive)
    }

    @Test fun themeFlagsDefaultToDarkDynamicNormalContrast() {
        val defaults = WaveThemeFlags()
        assertFalse(defaults.isLight)
        assertFalse(defaults.isHighContrast)
        assertTrue(defaults.dynamicColors)
    }
}

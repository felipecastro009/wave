package com.wave.music

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class FloatingNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun navigationFitsAvailableWidthAtDefaultFontScale() {
        assertNavigationWidth(fontScale = 1f)
    }

    @Test fun navigationFitsAvailableWidthAtLargeFontScale() {
        assertNavigationWidth(fontScale = 1.5f)
    }

    @Test fun rtlDragSelectsTheDestinationUnderTheFinger() {
        val selected = mutableIntStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                WaveTheme {
                    FloatingNavigation(selected.intValue, Neutral) { selected.intValue = it }
                }
            }
        }
        waitForNavigation()
        compose.onNodeWithTag("floating-navigation").performTouchInput {
            swipe(Offset(width * .875f, centerY), Offset(width * .125f, centerY))
        }
        compose.runOnIdle { assertEquals(3, selected.intValue) }
    }

    private fun assertNavigationWidth(fontScale: Float) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                WaveTheme {
                    Box(Modifier.requiredWidth(360.dp)) {
                        FloatingNavigation(0, Neutral) {}
                    }
                }
            }
        }
        waitForNavigation()
        val nav = compose.onNodeWithTag("floating-navigation")
        val width = nav.fetchSemanticsNode().boundsInRoot.width / compose.density.density
        assertTrue(width in 287.5f..360.5f)
    }

    private fun waitForNavigation() {
        compose.waitUntilAtLeastOneExists(hasTestTag("floating-navigation"), timeoutMillis = 5_000)
    }

    @Test fun navigationKeepsSelectionOnALightSurface() {
        val palette = contextual(Color(0xFFF5BA31), light = true)
        val selected = mutableIntStateOf(0)
        compose.setContent {
            WaveTheme {
                Box(Modifier.fillMaxSize().background(palette.surface).padding(bottom = 36.dp),
                    contentAlignment = Alignment.BottomCenter) {
                    FloatingNavigation(selected.intValue, palette) { selected.intValue = it }
                }
            }
        }
        waitForNavigation()
        compose.onNodeWithText(compose.activity.getString(R.string.nav_library)).performClick().assertIsSelected()
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            instrumentation.targetContext.openFileOutput("v6-navigation-light.png", Context.MODE_PRIVATE).use {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }
}

package com.wave.music

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.Locale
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
        compose.runOnIdle { assertEquals(2, selected.intValue) }
    }

    @Test fun allLocalesKeepThreeReachableTabsAndPhysicalDragOrder() {
        val tag = mutableStateOf("en")
        val selected = mutableIntStateOf(0)
        val activity = compose.activity
        val model = compose.runOnUiThread { visualFixtureModel(activity) }
        val panel = mutableStateOf(0f)
        compose.runOnUiThread {
            model.play(AdversarialCatalog.tracks)
            model.toggle()
        }
        val contexts = AppLanguages.languages.keys.associateWith { code ->
            val locale = Locale.forLanguageTag(code)
            activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                setLocale(locale)
                setLayoutDirection(locale)
            })
        }
        compose.setContent {
            val context = contexts.getValue(tag.value)
            val config = context.resources.configuration
            val direction = if (config.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
                LayoutDirection.Rtl else LayoutDirection.Ltr
            key(tag.value) {
                CompositionLocalProvider(
                    LocalContext provides context, LocalConfiguration provides config,
                    LocalLayoutDirection provides direction,
                    LocalDensity provides Density(LocalDensity.current.density, 1.3f)
                ) {
                    WaveTheme {
                        Column(Modifier.requiredWidth(320.dp)) {
                            val playback = model.playback.collectAsState().value
                            if (playback.hasStarted) {
                                MiniPlayer(model, playback, Neutral, {}, Modifier, panel, false,
                                    {}, {}, {}, {}, false, standalonePill = true)
                            }
                            FloatingNavigation(selected.intValue, Neutral) { selected.intValue = it }
                        }
                    }
                }
            }
        }
        for ((code, context) in contexts) {
            compose.runOnIdle { tag.value = code; selected.intValue = 0 }
            compose.waitForIdle()
            val tabs = listOf(R.string.nav_home, R.string.nav_search, R.string.nav_library).map {
                compose.onNodeWithContentDescription(context.getString(it)).assertIsDisplayed()
            }
            val bounds = tabs.map { it.fetchSemanticsNode().boundsInRoot }
            val rtl = code in setOf("ar", "he", "fa", "ur")
            val cover = compose.onNodeWithTag("orbital-artwork", true).fetchSemanticsNode().boundsInRoot
            val controls = compose.onNodeWithTag("orbital-capsule", true).fetchSemanticsNode().boundsInRoot
            val slider = compose.onNodeWithTag("mini-progress", true).fetchSemanticsNode().boundsInRoot
            assertTrue(code, if (rtl) controls.right <= cover.left else cover.right <= controls.left)
            assertTrue(code, slider.top >= controls.bottom - 1f && slider.bottom <= bounds.first().top + 1f)
            assertTrue(code, bounds.zipWithNext().all { (a, b) ->
                if (rtl) a.left >= b.right - 1f else a.right <= b.left + 1f
            })
            tabs[1].performClick().assertIsSelected()
            compose.onNodeWithTag("floating-navigation").performTouchInput {
                swipe(center, Offset(width * (if (rtl) .1f else .9f), centerY))
            }
            compose.runOnIdle { assertEquals(code, 2, selected.intValue) }
            tabs[2].assertIsSelected()
            compose.onNodeWithText(context.getString(R.string.nav_library)).assertIsDisplayed()
        }
    }

    @Test fun iconsSettleWithoutReversingInEitherDirection() {
        val selected = mutableIntStateOf(1)
        val rtl = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides
                if (rtl.value) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                WaveTheme { FloatingNavigation(selected.intValue, Neutral) { selected.intValue = it } }
            }
        }
        waitForNavigation()
        fun positions() = (0..2).map {
            compose.onNodeWithTag("nav-icon-$it", true).fetchSemanticsNode().boundsInRoot.center.x
        }
        for (reverse in listOf(false, true)) {
            compose.runOnIdle { rtl.value = reverse }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            try {
                for (target in listOf(2, 0, 1)) {
                    val frames = mutableListOf(positions())
                    compose.runOnUiThread { selected.intValue = target }
                    repeat(22) {
                        compose.mainClock.advanceTimeByFrame()
                        frames.add(positions())
                    }
                    assertTrue("transition did not run", (0..2).any { i ->
                        kotlin.math.abs(frames.first()[i] - frames.last()[i]) > 10f
                    })
                    for (index in 0..2) {
                        val path = frames.map { it[index] }
                        val distance = kotlin.math.abs(path.last() - path.first())
                        val travel = path.zipWithNext().sumOf { (a, b) -> kotlin.math.abs(a - b).toDouble() }
                        assertTrue("rtl=$reverse target=$target icon=$index path=$path", travel <= distance + 3)
                    }
                }
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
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
        assertTrue(width in 231.5f..232.5f)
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
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.nav_library)).performClick().assertIsSelected()
        compose.waitForIdle()
        val screenshot = compose.onNodeWithTag("floating-navigation").captureToImage().asAndroidBitmap()
        try {
            compose.activity.openFileOutput("v6-navigation-light.png", Context.MODE_PRIVATE).use {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }
}

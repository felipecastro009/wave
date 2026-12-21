package com.wave.music

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/** Screenshots and accessible actions of the existing UI with synthetic media only. */
class LocalizedMiniPlayerGateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private data class Profile(val locale: String, val font: Float, val width: Int, val theme: ThemeMode,
        val direction: LayoutDirection, val title: String)

    @Test fun portugueseLightAtStandardText() = check(Profile(
        "pt-BR", 1f, 384, ThemeMode.Light, LayoutDirection.Ltr,
        "Memórias de uma estação de rádio no fim da tarde (versão instrumental do Festival de Inverno)"
    ))

    @Test fun arabicDarkPreservesReversedLayoutAndRelativeSeek() = check(Profile(
        "ar", 1f, 384, ThemeMode.Dark, LayoutDirection.Rtl,
        "رحلة موسيقية عبر المدن الساحلية في أمسية شتوية وتسجيل الحفل الكامل"
    ))

    @Test fun dutchCompactDarkKeepsActionsWithEnlargedFont() = check(Profile(
        "nl", 1.5f, 320, ThemeMode.Dark, LayoutDirection.Ltr,
        "Zomeravondopnamen van het internationale kamerorkest in de grote concertzaal"
    ))

    private fun check(profile: Profile) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val target = inst.targetContext
        assertEquals("com.wave.music.synctest", target.packageName)
        val locale = Locale.forLanguageTag(profile.locale)
        val config = Configuration(compose.activity.resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
        val localized = compose.activity.createConfigurationContext(config)
        val english = compose.activity.createConfigurationContext(Configuration(config).apply { setLocale(Locale.US) })
        val progressLabel = localized.getString(R.string.track_progress)
        assertNotEquals(english.getString(R.string.track_progress), progressLabel)
        val density = compose.activity.resources.displayMetrics.density
        val model = compose.runOnUiThread { visualFixtureModel(compose.activity) }
        assertFalse(model.realPlayback)
        val first = AdversarialCatalog.tracks.first().copy(title = profile.title, seconds = 200, isPodcast = false)
        val second = AdversarialCatalog.tracks.first { it.id != first.id && it.available }
        val panel = mutableStateOf(0f)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
                LocalDensity provides Density(density, profile.font),
                LocalLayoutDirection provides profile.direction
            ) {
                val playback by model.playback.collectAsState()
                WaveTheme(profile.theme) {
                    if (playback.hasStarted) {
                        Box(Modifier.width(profile.width.dp).testTag("beta13-mini-fixture")) {
                            MiniPlayer(model, playback, Neutral, {}, Modifier, panel,
                                false, {}, {}, {}, {}, false, standalonePill = true)
                        }
                    }
                }
            }
        }
        compose.runOnUiThread {
            model.play(listOf(first, second))
            model.toggle()
            model.seek(.50f)
        }
        val title = compose.onNodeWithText(profile.title, useUnmergedTree = true).assertIsDisplayed()
        val titleLayouts = mutableListOf<TextLayoutResult>()
        title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
        assertEquals(1, titleLayouts.single().lineCount)
        assertTrue("long title should ellipsize, but remain in semantics", titleLayouts.single().isLineEllipsized(0))
        val slider = compose.onNodeWithTag("mini-progress", useUnmergedTree = true).assertIsDisplayed()
        val art = compose.onNodeWithTag("orbital-artwork", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val controls = compose.onNodeWithTag("orbital-capsule", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val text = title.fetchSemanticsNode().boundsInRoot
        val sliderBounds = slider.fetchSemanticsNode().boundsInRoot
        val sem = slider.fetchSemanticsNode().config
        assertTrue(profile.locale, progressLabel in sem[SemanticsProperties.ContentDescription])
        assertEquals(48f, sliderBounds.height / density, .5f)
        assertEquals(48f, controls.height / density, .5f)
        assertTrue("no action/seek overlap", sliderBounds.top >= controls.bottom - 1f)
        when (profile.direction) {
            LayoutDirection.Ltr -> assertTrue("art > title > actions", art.right <= text.left + 1f && text.right <= controls.left + 1f)
            LayoutDirection.Rtl -> assertTrue("mirrored art > title > actions", art.left >= text.right - 1f && text.left >= controls.right - 1f)
        }
        compose.onNodeWithContentDescription(localized.getString(R.string.play)).assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription(localized.getString(R.string.next_track)).assertIsDisplayed().assertHasClickAction()
        val labels = listOf(localized.getString(R.string.skip_back_10), localized.getString(R.string.skip_forward_10))
        val actions = sem[SemanticsActions.CustomActions]
        assertEquals(labels, actions.map { it.label })
        compose.runOnIdle { assertTrue(actions[1].action()) }
        compose.waitUntil(timeoutMillis = 3_000) { model.progress.value > .54f }
        val reverse = slider.fetchSemanticsNode().config[SemanticsActions.CustomActions][0]
        compose.runOnIdle { assertTrue(reverse.action()) }
        compose.waitUntil(timeoutMillis = 3_000) { model.progress.value < .51f }
        compose.runOnIdle {
            assertEquals(.50f, model.progress.value, .005f)
            assertEquals(PlaybackPhase.Paused, model.playback.value.phase)
        }
        val output = File(target.filesDir, "qa-beta13-visual").apply { if (!isDirectory) check(mkdirs()) }
        val file = File(output, "${profile.locale}.png")
        compose.onNodeWithTag("beta13-mini-fixture").captureToImage().asAndroidBitmap().let { bmp ->
            file.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        compose.onNodeWithContentDescription(localized.getString(R.string.play)).performClick()
        compose.runOnIdle { assertEquals(PlaybackPhase.Playing, model.playback.value.phase) }
        compose.onNodeWithContentDescription(localized.getString(R.string.pause)).performClick()
        compose.runOnIdle { assertEquals(PlaybackPhase.Paused, model.playback.value.phase) }
        compose.onNodeWithContentDescription(localized.getString(R.string.next_track)).performClick()
        compose.runOnIdle {
            assertEquals(second.id, model.playback.value.track.id)
            assertEquals(PlaybackPhase.Paused, model.playback.value.phase)
        }
        inst.sendStatus(2, Bundle().apply {
            putString("wave-beta13-visual", "locale=${profile.locale}; density=$density; widthDp=${profile.width}; font=${profile.font}; " +
                "theme=${profile.theme}; layout=${profile.direction}; sliderDp=${sliderBounds.height / density}; " +
                "overlapPx=${(controls.bottom - sliderBounds.top).coerceAtLeast(0f)}; seek=50/55/50%; playPauseNext=true; captured=true")
        })
    }
}

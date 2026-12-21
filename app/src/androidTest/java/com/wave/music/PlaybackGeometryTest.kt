package com.wave.music

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlaybackGeometryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun orbitalFaceAndCoverHaveClearanceAndKeepShapeWhilePaused() {
        val model = compose.runOnUiThread { visualFixtureModel(compose.activity) }
        val track = AdversarialCatalog.tracks.first()
        val panelProgress = mutableStateOf(0f)
        compose.setContent {
            val playback by model.playback.collectAsState()
            WaveTheme {
                if (playback.hasStarted) {
                    MiniPlayer(model, playback, Neutral, {}, Modifier, panelProgress,
                        false, {}, {}, {}, {}, false, standalonePill = true)
                }
            }
        }
        compose.onNodeWithTag("orbital-capsule", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnUiThread { model.play(listOf(track)) }
        fun bounds(key: String): Rect = compose.onNodeWithTag(key, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val outer = bounds("orbital-capsule")
        val face = bounds("orbital-face")
        val art = bounds("orbital-artwork")
        val density = compose.activity.resources.displayMetrics.density
        // Messages carry the measured values so a device failure names the exact geometry.
        val measured = "densidade=$density cápsula=$outer face=$face capa=$art"
        assertTrue("O disco deve ser quadrado: $measured", abs(face.width - face.height) <= 1f)
        assertTrue("O disco deve medir 40 dp: $measured", abs(face.width / density - 40f) <= .5f)
        assertTrue("A cápsula deve medir 48 dp: $measured", abs(outer.height / density - 48f) <= .5f)
        assertTrue("A capa deve medir 48 dp: $measured", abs(art.width / density - 48f) <= .5f)
        assertTrue("Capa e controles devem ter a mesma linha central: $measured", kotlin.math.abs(outer.center.y - art.center.y) <= 1f)
        assertTrue("A face deve ter folga em todo o perímetro: $measured", face.left > outer.left &&
            face.right < outer.right && face.top > outer.top && face.bottom < outer.bottom)
        val slider = bounds("mini-progress")
        assertTrue("O slider do mini player deve ter alvo de 48 dp: slider=$slider $measured",
            abs(slider.height / density - 48f) <= .5f)
        assertTrue("O slider não deve sobrepor os controles: slider=$slider $measured",
            slider.top >= outer.bottom - 1f)
        // Physical taps in the Compose fixture prove the widened slider does not steal the
        // neighboring Pause control, and that the formerly clipped lower edge can seek.
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.pause))
            .performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(PlaybackPhase.Paused, model.playback.value.phase) }
        val paused = bounds("orbital-face")
        assertTrue("Pausa preserva o disco: antes=$face depois=$paused",
            abs(face.width - paused.width) <= 1f && abs(face.height - paused.height) <= 1f &&
                abs(face.left - paused.left) <= 1f && abs(face.top - paused.top) <= 1f)
        compose.onNodeWithTag("mini-progress", useUnmergedTree = true).performTouchInput {
            click(Offset(width * .75f, height - 3f))
        }
        compose.waitUntil(timeoutMillis = 3_000) { model.progress.value > .55f }
        compose.runOnIdle { assertEquals(PlaybackPhase.Paused, model.playback.value.phase) }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
            putString("wave_geometry", "sliderDp=${slider.height / density}; overlapPx=${(outer.bottom - slider.top).coerceAtLeast(0f)}; pauseTap=true; bottomSeekTap=true")
        })
    }
}

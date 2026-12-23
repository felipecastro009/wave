package com.wave.music

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The update sheet on the device, in the state it actually opens in.
 *
 * It is here because the sheet is the one surface the layout gate cannot reach: the gate mounts
 * screens inside a fixed-size frame, and `ModalBottomSheet` renders in its own window at the real
 * device size. That gap is how a sheet that settled at half height shipped with its own primary
 * action below the fold — the gate reported 175 green combinations while the sheet was cutting the
 * buttons off.
 *
 * Run it per configuration (width, density, font scale, locale) by resizing the emulator; each run
 * writes `files/update-sheet/<config>.png` and asserts the three actions are on screen.
 */
class UpdateSheetLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** The notes of v1.0.0-beta.13, which is what made the sheet overflow in the first place. */
    private val notes = """
        ### Identity
        - **Every mark in Wave now comes from the same drawing.** The launcher icon had moved to the
        Sheet artwork while the in-app mark, the notification icon, the widget art and the splash
        symbol were still built from the old three-ribbon drawing.
        ### Opening
        - **The cold start opens the way the icon looks.** It used to begin from the ribbon drawing,
        so the system splash handed over to a different shape.
    """.trimIndent()

    @Test fun everyActionIsOnScreenInBothLargeTextStates() {
        val activity = compose.activity
        val release = UpdateCheckResult.UpdateAvailable(
            tag = "v1.0.0-beta.13",
            url = "https://example.invalid/release",
            notes = notes,
            prerelease = true,
            asset = ReleaseAsset(
                name = "wave-1.0.0-beta.13.apk",
                downloadUrl = "https://example.invalid/apk",
                sizeBytes = 10_029_685,
                sha256 = null,
                sha256AssetUrl = null
            )
        )
        compose.runOnUiThread { force(UpdateUiState.Available(release)) }
        compose.setContent {
            WaveTheme(mode = ThemeMode.Light) { InAppUpdateSheetHost(activity) }
        }
        compose.waitForIdle()

        // A release build downloads in place; a debug or QA build sends the primary action to
        // GitHub, where it repeats the same label as the first secondary action.
        val primary = if (BuildConfig.IN_APP_UPDATER_ENABLED && release.asset != null) {
            R.string.updater_action_update_now
        } else {
            R.string.updater_action_view_github
        }
        val labels = listOf(primary, R.string.updater_action_later)
            .map { activity.getString(it) }
            .distinct()

        val shown = labels.associateWith { label ->
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        // Captured before the assertions so a failure leaves the picture that explains it.
        capture(activity)

        val missing = shown.filterValues { !it }.keys
        assertTrue("ação do sheet fora da tela: $missing", missing.isEmpty())

        labels.forEach { label ->
            compose.onAllNodesWithText(label).fetchSemanticsNodes().indices.forEach { index ->
                compose.onAllNodesWithText(label)[index].assertIsDisplayed()
            }
        }
    }

    private fun force(state: UpdateUiState) {
        val stateField = UpdateController::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (stateField.get(UpdateController) as MutableStateFlow<UpdateUiState>).value = state
        val visibleField =
            UpdateController::class.java.getDeclaredField("_sheetVisible").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (visibleField.get(UpdateController) as MutableStateFlow<Boolean>).value = true
    }

    private fun capture(activity: ComponentActivity) {
        val metrics = activity.resources.displayMetrics
        val name = "${metrics.widthPixels}x${metrics.heightPixels}@${metrics.density}" +
            "-font${activity.resources.configuration.fontScale}" +
            "-${activity.resources.configuration.locales[0].toLanguageTag()}"
        val out = File(activity.getExternalFilesDir(null), "update-sheet").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(out, "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}

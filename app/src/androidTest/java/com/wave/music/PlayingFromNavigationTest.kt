package com.wave.music

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

/**
 * The label under the player opens the place playback started from.
 *
 * Some of those places are context, not a destination: search is a mode inside the Buscar tab, and
 * the event log keeps the word `search` as the surface. Navigating to the route the queue declared is
 * what asked `NavController` for a destination the graph does not register — the tap threw instead of
 * opening anything. This proves the tap on a queue declared from search lands on Buscar.
 *
 * The route is set through the model, not by typing in Buscar: the search field, the query and the
 * result rows have their own coverage, and what this test is about is the tap on the label.
 */
class PlayingFromNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext

    @Test
    fun theOriginLabelOfAQueueStartedInSearchOpensTheBuscarTab() {
        // Without the grant, the notification dialog opens over the app and swallows the taps.
        if (Build.VERSION.SDK_INT >= 33) {
            inst.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        // A fresh install starts on onboarding, and the fixture Home is only behind it.
        OnboardingPrefs.markCompleted(app)
        ActivityScenario.launch<MainActivity>(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var model: MusicModel
            scenario.onActivity {
                activity = it
                model = ViewModelProvider(it)[MusicModel::class.java]
            }

            // Any playback opens the player; the fixture Home is enough and needs no network.
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasContentDescription(activity.getString(R.string.play), substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodes(hasContentDescription(activity.getString(R.string.play), substring = true))
                .onFirst().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("orbital-artwork"), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }

            // Re-declare what is playing as a queue started from search.
            val label = activity.getString(R.string.playing_from_search, "teste")
            activity.runOnUiThread {
                val state = model.playback.value
                model.playFrom(PlayingFrom(label, route = "search"), state.queue, state.track)
            }

            compose.onNodeWithTag("orbital-artwork", useUnmergedTree = true).performTouchInput { click(center) }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(label, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasText(label, substring = true)).performClick()
            compose.waitForIdle()

            // The label opened Buscar and collapsed the player, instead of asking the graph for
            // "search". A crash here leaves no activity, and the assertions below never run.
            compose.onNode(hasText(activity.getString(R.string.nav_search)) and isSelected()).assertIsDisplayed()
            compose.onNodeWithTag("player-shared-cover", useUnmergedTree = true).assertDoesNotExist()
        }
    }
}

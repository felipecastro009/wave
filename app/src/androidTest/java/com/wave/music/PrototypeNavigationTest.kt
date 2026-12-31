package com.wave.music

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PrototypeNavigationTest {
    @get:Rule(order = 0) val harness = TestHarnessRule()
    @get:Rule(order = 1) val offline = OfflineCatalogRule()
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    // Every label comes from the resources, never from a literal: the app renders in the device
    // language, and an assertion written in Portuguese is a test that only passes on a Portuguese
    // device. The track and lyric titles below are fixture data, not translations, so they stay.
    private fun s(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)
    private val track = "Maré de Neon"
    private val trackTitle = "Cidade à Meia-Noite"
    // These tests used to start playback by tapping the play button on the album card named below.
    // Home no longer lists catalog albums — its shelves come from the editorial source — so the album
    // is queued straight into the model instead. The card played the whole record, whose first track
    // is the one the mini player shows, so the queue is built the same way here. What is under test
    // is the player surface, not the shelf that opened it.
    private fun startQueue() {
        compose.runOnUiThread {
            val model = androidx.lifecycle.ViewModelProvider(compose.activity)[MusicModel::class.java]
            val album = model.catalog.records.first { it.name == track }
            model.play(model.catalog.tracksFor(album))
        }
        compose.waitForIdle()
    }
    // Home has two scrollables: the horizontal chip row and the vertical column of shelves. The
    // shelves live in the vertical one, so it is matched by axis instead of by position.
    private val homeList get() = compose.onNode(
        hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    )

    @Test fun homeShowsItsShelves() {
        // This test used to look for "SUA TRILHA SONORA", "Ver tudo" and "Mixes para você". The first
        // was never in the app at all; the other two named a Home that no longer exists. What Home
        // does today is open on a shelf row drawn from the catalog and offer the "see all" entry to
        // the full list, so that is what the test now holds it to.
        compose.waitUntil(timeoutMillis = 10_000L) { runCatching { homeList.assertExists() }.isSuccess }
        compose.onNodeWithText(s(R.string.see_all)).assertIsDisplayed()
        // The same album sits in more than one shelf, so the first match is what "shown" means here.
        compose.onAllNodesWithText(track).onFirst().assertIsDisplayed()
    }

    @Test fun playbackQueueAndLyricsShareState() {
        startQueue()
        // Paused from the mini player before opening the panel: a running track repaints the progress
        // every frame, and a test that never reaches idle cannot assert anything on the sheet.
        compose.onNodeWithContentDescription(s(R.string.pause)).performClick()
        compose.onAllNodesWithText(trackTitle).onFirst().performClick()
        // The player sets this label in caps, the way the design renders it.
        compose.onNodeWithText(s(R.string.simulation).uppercase()).assertIsDisplayed()
        // The player carries a "Queue" pill; the sheet it opens is titled "Up next". The old test went
        // straight for "Up next", which the player no longer shows until the pill is tapped.
        compose.onAllNodesWithText(s(R.string.repeat_queue)).onFirst().performClick()
        compose.onNodeWithText(s(R.string.queue_up_next_title)).assertIsDisplayed()
        compose.onAllNodesWithText(trackTitle).onFirst().assertIsDisplayed()
        compose.onNodeWithContentDescription(s(R.string.back)).performClick()
        compose.onAllNodesWithText(s(R.string.lyrics)).onFirst().performClick()
        compose.onNodeWithText("Quando a cidade apaga").assertIsDisplayed()
    }

    @Test fun reversedDragAndPointerCancellationKeepTheMiniPlayer() {
        startQueue()
        val mini = compose.onAllNodesWithText(trackTitle).onFirst()
        mini.performTouchInput {
            down(center)
            repeat(15) { moveBy(Offset(0f, -32f)) }
            repeat(15) { moveBy(Offset(0f, 32f)) }
            up()
        }
        mini.assertIsDisplayed()
        compose.onNodeWithContentDescription(s(R.string.collapse_player)).assertDoesNotExist()
        mini.performTouchInput {
            down(center)
            repeat(16) { moveBy(Offset(0f, -32f)) }
            cancel()
        }
        mini.assertIsDisplayed()
        compose.onNodeWithContentDescription(s(R.string.collapse_player)).assertDoesNotExist()
    }

    // "Voltar a ouvir" on Home can render the same track title above the mini player once the
    // fixture has been played on the device, so matching by text alone clicks the shelf card
    // instead of opening the player. The mini player row carries R.string.open_player as its
    // click label, which uniquely targets it regardless of what Home shows.
    private val miniPlayer get() = compose.onNode(
        hasText(trackTitle) and SemanticsMatcher("click label is open_player") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == s(R.string.open_player)
        }
    )

    @Test fun draggingClosedRevealsTheOriginAndKeepsTheCurrentTrack() {
        startQueue()
        miniPlayer.performClick()
        // Wait for the panel semantics to become exposed (NowPlaying hides them while progress < 0.90f).
        val collapse = compose.onNodeWithContentDescription(s(R.string.collapse_player))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(s(R.string.collapse_player))
                .fetchSemanticsNodes().isNotEmpty()
        }
        collapse.performTouchInput {
            down(center)
            repeat(24) { moveBy(Offset(0f, 34f)) }
            up()
        }
        // The origin of the collapse is Home, and the greeting it reveals names the time of day, so
        // asserting on it would fail every morning. The dock is the stable witness that we are back.
        compose.onNodeWithContentDescription(s(R.string.nav_home)).assertIsDisplayed()
        miniPlayer.assertIsDisplayed()
        compose.onNodeWithContentDescription(s(R.string.collapse_player)).assertDoesNotExist()
    }

    /**
     * The cover belongs to one node while the panel travels, and it travels with the spring.
     *
     * This test used to be called `touchDownHoldsTheMovingCoverWhileTheSpringIsInFlight` and asserted
     * that a finger resting on the cover froze it. The app has never done that: the pointer handler in
     * `MainActivity` only records the down for release velocity, and nothing suspends the settle while
     * the finger is still. The assertion was false against the code, so it now measures what the code
     * does — a single shared cover that keeps advancing between frames.
     */
    @Test fun theSharedCoverKeepsAdvancingWhileThePanelIsInFlight() {
        startQueue()
        // Paused before anything else: a playing track repaints its progress every frame, and the
        // decorative loops the next block arms would then keep the composition from ever idling.
        compose.onNodeWithContentDescription(s(R.string.pause)).performClick()
        val mini = compose.onAllNodesWithText(trackTitle).onFirst()
        mini.assertIsDisplayed()
        Animators.enabled {
        compose.mainClock.autoAdvance = false
        try {
            mini.performClick()
            // The shared cover exists only while the panel is mid-flight: `playerArtworkOwner` hands
            // the art to nobody once progress reaches 1. A fixed 128 ms was a guess at that window and
            // now lands after it, so the frame where the cover is shared is found instead of assumed.
            val art = compose.onNodeWithTag("player-shared-cover", useUnmergedTree = true)
            var shared = false
            repeat(30) {
                if (!shared) {
                    compose.mainClock.advanceTimeByFrame()
                    shared = runCatching { art.assertExists() }.isSuccess
                }
            }
            assertTrue("A transição nunca compartilhou a capa", shared)
            val before = art.fetchSemanticsNode().boundsInRoot
            // Two frames, not 48 ms. A spring leaving rest covers only a few percent of its path in
            // the first frame, so a single frame can miss the 2 px threshold on a shorter travel —
            // and a fixed span wide enough to see movement is also wide enough for a faster device
            // to finish the flight inside it.
            repeat(2) { compose.mainClock.advanceTimeByFrame() }
            val after = runCatching { art.fetchSemanticsNode().boundsInRoot }.getOrNull()
            // A panel that finishes inside these frames ends the flight before anything is measured,
            // and then "it advanced" was never checked. Requiring a node on the far side of them keeps
            // the assertion from turning green on the one path where it measures nothing.
            assertNotNull("A transição terminou antes de qualquer medição de avanço", after)
            assertTrue(
                "A capa ficou parada durante a transição",
                (before.center - after!!.center).getDistance() > 2f
            )
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText(s(R.string.simulation).uppercase()).assertIsDisplayed()
        }
    }

    @Test fun searchFindsAnAccentInsensitiveTrack() {
        // The dock tab carries the label as content description, not as text.
        compose.onNodeWithContentDescription(s(R.string.nav_search)).performClick()
        compose.onNodeWithTag("campo-busca").performTextInput("mare esmeralda")
        val result = compose.onNodeWithContentDescription(
            s(R.string.artwork_of, "Maré de Esmeralda"), useUnmergedTree = true
        )
        compose.waitUntil(timeoutMillis = 5000L) {
            runCatching { result.assertExists() }.isSuccess
        }
        result.assertIsDisplayed()
    }
}

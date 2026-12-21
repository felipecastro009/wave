package com.wave.music

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

class OnboardingGateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val finish = mutableListOf<Unit>()
    private val sync = mutableListOf<Pair<Boolean, Boolean>>()
    private var connectionRequests = 0
    private val preferences get() = compose.activity.getSharedPreferences("qa_onboarding_isolated", Context.MODE_PRIVATE)
    private val density get() = compose.activity.resources.displayMetrics.density
    private val scope = "qa-onboarding-fictional-account"

    @Test fun signedInWideLightGeometry() = start(true, 1f, 384, ThemeMode.Light, "pt-BR").let { c ->
        advance(c, true, "wide-light")
        assertFooter(c)
    }

    @Test fun signedInCompactDarkLargeTypeGeometry() = start(true, 1.75f, 320, ThemeMode.Dark, "pt-BR").let { c ->
        advance(c, true, "compact-dark")
        assertFooter(c)
    }

    @Test fun signedInArabicRtlLargeTypeGeometry() = start(true, 1.5f, 320, ThemeMode.Dark, "ar").let { c ->
        advance(c, true, "rtl-dark")
        assertFooter(c, true)
    }

    @Test fun anonymousHasThreeStepsAndNeverWritesSync() = start(false, 1.5f, 320, ThemeMode.Dark, "pt-BR").let { c ->
        advance(c, false, "anonymous")
        label(c, R.string.onboarding_continue_without_account).assertIsDisplayed().performClick()
        assertEquals(1, finish.size)
        assertTrue(sync.isEmpty())
        assertNull(SyncPreferences.autoDecision(preferences, scope))
        assertEquals(0, connectionRequests)
    }

    @Test fun signedInSavingDefaultRejectsHistory() = start(true, 1f, 384, ThemeMode.Light, "pt-BR").let { c ->
        advance(c, true, "default")
        compose.onNodeWithContentDescription(c.getString(R.string.sync_history_title)).performScrollTo().assertIsNotEnabled().assertIsOff()
        label(c, R.string.onboarding_save_preferences).performClick()
        assertSaved(false, false)
    }

    @Test fun signedInDisablingAutoClearsHistoryAndConfigureLaterTurnsBothOff() =
        start(true, 1.5f, 320, ThemeMode.Dark, "pt-BR", initialAuto = true, initialHistory = true).let { c ->
            advance(c, true, "opt-out")
            val auto = compose.onNodeWithContentDescription(c.getString(R.string.onboarding_sync_auto))
            val history = compose.onNodeWithContentDescription(c.getString(R.string.sync_history_title))
            auto.performScrollTo().assertIsOn().performClick()
            history.performScrollTo().assertIsNotEnabled().assertIsOff()
            auto.performScrollTo().performClick()
            history.performScrollTo().assertIsEnabled().assertIsOff().performClick().assertIsOn()
            label(c, R.string.rc_continue_without_sync).performClick()
            assertSaved(false, false)
        }

    @Test fun explicitOptInPersistsSeparateFakeScope() = start(true, 1f, 384, ThemeMode.Light, "pt-BR").let { c ->
        advance(c, true, "opt-in")
        compose.onNodeWithContentDescription(c.getString(R.string.onboarding_sync_auto)).performScrollTo().performClick()
        compose.onNodeWithContentDescription(c.getString(R.string.sync_history_title)).performScrollTo().performClick()
        label(c, R.string.onboarding_save_preferences).performClick()
        assertSaved(true, true)
        assertNull(SyncPreferences.autoDecision(preferences, "qa-onboarding-other-account"))
    }

    @Test fun leaveReopenedBothOnUnchanged() = verifyLeave(true, true)
    @Test fun leaveReopenedAutoOnlyUnchanged() = verifyLeave(true, false)
    @Test fun leaveReopenedBothOffUnchanged() = verifyLeave(false, false)
    private fun verifyLeave(auto: Boolean, history: Boolean) {
        val c = start(true, 1f, 384, ThemeMode.Light, "pt-BR", auto, history, true)
        advance(c, true, "reopened")
        compose.onNodeWithContentDescription(c.getString(R.string.onboarding_sync_auto)).performScrollTo().performClick()
        label(c, R.string.rc_leave_unchanged).performClick()
        assertTrue(sync.isEmpty()); assertEquals(1, finish.size)
        assertEquals(auto, SyncPreferences.autoDecision(preferences, scope))
        assertEquals(history, SyncPreferences.historyEnabled(preferences, scope))
    }
    private fun assertSaved(auto: Boolean, history: Boolean) {
        assertEquals(listOf(auto to history), sync)
        assertEquals(1, finish.size)
        assertEquals(auto, SyncPreferences.autoDecision(preferences, scope))
        assertEquals(history, SyncPreferences.historyEnabled(preferences, scope))
        assertEquals(0, connectionRequests)
    }

    private fun label(c: Context, id: Int) = compose.onNodeWithText(c.getString(id))
    private fun primary(c: Context): SemanticsNodeInteraction {
        val old = hasText(c.getString(R.string.onboarding_next))
        val clearer = hasText(c.getString(R.string.onboarding_save_preferences))
        return compose.onNode(old or clearer)
    }
    private fun assertFooter(c: Context, rtl: Boolean = false) {
        val back = compose.onNodeWithContentDescription(c.getString(R.string.back)).assertIsDisplayed().assertHasClickAction()
        val primary = primary(c).assertIsDisplayed().assertHasClickAction()
        val later = label(c, R.string.rc_continue_without_sync).assertIsDisplayed().assertHasClickAction()
        val a = back.fetchSemanticsNode().boundsInRoot
        val b = primary.fetchSemanticsNode().boundsInRoot
        val d = later.fetchSemanticsNode().boundsInRoot
        val root = compose.onNodeWithTag("onboarding-case").fetchSemanticsNode().boundsInRoot
        val delta = kotlin.math.abs(a.center.y - b.center.y) / density
        for (rect in listOf(a, b, d)) {
            assertTrue("action must be >=48 dp high: ${rect.height / density}", rect.height / density >= 47.5f)
            assertTrue("action must fit inside root", rect.left >= root.left - 1f && rect.right <= root.right + 1f &&
                rect.top >= root.top - 1f && rect.bottom <= root.bottom + 1f)
        }
        assertTrue("back and CTA should share a row center; actual offset=$delta dp", delta <= 1f)
        label(c, R.string.onboarding_save_preferences).assertIsDisplayed().assertHasClickAction()
        println("ONBOARDING_GEOMETRY offsetDp=$delta backDp=${a.height / density} primaryDp=${b.height / density} laterDp=${d.height / density} rtl=$rtl")
        assertTrue("later should be below both actions", d.top >= maxOf(a.bottom, b.bottom) - 1f)
        if (rtl) assertTrue("mirrored back button", b.right <= a.left + 1f)
        else assertTrue("back precedes CTA", a.right <= b.left + 1f)
        back.performClick()
        label(c, R.string.onboarding_account_title).assertExists()
        label(c, R.string.onboarding_next).performClick()
        label(c, R.string.onboarding_sync_title).assertExists()
        assertTrue(sync.isEmpty())
    }
    private fun advance(c: Context, signed: Boolean, name: String) {
        listOf(R.string.onboarding_welcome_title, R.string.onboarding_setup_title,
            R.string.onboarding_account_title).forEachIndexed { i, step ->
            label(c, step).assertExists()
            save("$name-step-${i + 1}")
            when (i) {
                0 -> label(c, R.string.onboarding_start).performClick()
                1 -> label(c, R.string.onboarding_next).performClick()
                2 -> if (signed) label(c, R.string.onboarding_next).performClick()
            }
        }
        if (signed) {
            label(c, R.string.onboarding_sync_title).assertExists()
            save("$name-step-4")
        }
    }
    private fun save(name: String) {
        val i = InstrumentationRegistry.getInstrumentation()
        val folder = File(i.targetContext.filesDir, "onboarding-gate").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use {
            compose.onNodeWithTag("onboarding-case").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    private fun start(signed: Boolean, font: Float, width: Int, theme: ThemeMode, language: String,
                      initialAuto: Boolean = false, initialHistory: Boolean = false, revisiting: Boolean = false): Context {
        require(compose.activity.packageName == "com.wave.music.synctest")
        preferences.edit().clear().commit()
        if (revisiting) { SyncPreferences.setAuto(preferences, scope, initialAuto); SyncPreferences.setHistory(preferences, scope, initialHistory) }
        val loc = Locale.forLanguageTag(language)
        val config = Configuration(compose.activity.resources.configuration).apply {
            setLocale(loc); setLayoutDirection(loc)
        }
        val c = compose.activity.createConfigurationContext(config)
        val themeChoice = mutableStateOf(theme)
        val rtl = if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr
        compose.setContent {
            CompositionLocalProvider(LocalContext provides c, LocalConfiguration provides config,
                LocalDensity provides Density(density, font), LocalLayoutDirection provides rtl) {
                WaveTheme(themeChoice.value) {
                    Box(Modifier.width(width.dp).testTag("onboarding-case")) {
                        OnboardingScreen(compose.activity, themeChoice.value, { themeChoice.value = it },
                            signed, if (signed) AccountProfile("Conta fictícia") else null,
                            "BR", true, {}, { connectionRequests++ }, { finish += Unit },
                            revisiting = revisiting, initialAutoSync = initialAuto, initialHistory = initialHistory,
                            onSaveSyncPreferences = { auto, history ->
                                SyncPreferences.setAuto(preferences, scope, auto)
                                SyncPreferences.setHistory(preferences, scope, history)
                                sync += (auto to history)
                            })
                    }
                }
            }
        }
        return c
    }
}

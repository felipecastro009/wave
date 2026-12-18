package com.wave.music

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale
import androidx.lifecycle.ViewModelProvider

/** Real settings entry point; all account identities and actions here are test-only fakes. */
class SettingsAccountGateTest {
    @get:Rule(order = 0) val offline = OfflineCatalogRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private var signIns = 0
    private var signOuts = 0
    private val signed = mutableStateOf(true)
    private val name = "Lia Mar"
    private val handle = "@liamar"
    private val longName = "Alexandria do Vale das Ondas e das Marés"
    private fun ctx(tag: String): Context {
        val loc = Locale.forLanguageTag(tag)
        val config = Configuration(compose.activity.resources.configuration).apply { setLocale(loc); setLayoutDirection(loc) }
        return compose.activity.createConfigurationContext(config)
    }
    private fun text(c: Context, key: String): String {
        val id = c.resources.getIdentifier(key, "string", compose.activity.packageName)
        require(id != 0) { key }
        return c.getString(id)
    }
    private fun start(width: Int = 384, scale: Float = 1f, tag: String = "pt-BR",
                      person: String = name, logged: Boolean = true): Context {
        require(compose.activity.packageName == "com.wave.music.synctest")
        val a = compose.activity
        val c = ctx(tag)
        signed.value = logged
        lateinit var model: MusicModel
        compose.runOnUiThread {
            model = ViewModelProvider(a, object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(clazz: Class<T>): T =
                    MusicModel(a.application, AdversarialCatalog) as T
            })[MusicModel::class.java]
        }
        val density = a.resources.displayMetrics.density
        compose.setContent {
            CompositionLocalProvider(androidx.activity.compose.LocalActivityResultRegistryOwner provides a,
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner provides a, LocalContext provides c,
                LocalConfiguration provides c.resources.configuration,
                LocalDensity provides Density(density, scale),
                LocalLayoutDirection provides if (tag == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                WaveTheme(ThemeMode.Light) {
                    Box(Modifier.width(width.dp).testTag("settings-fixture")) {
                        AppLanguages.Settings(a, {}, signed.value, { signIns++ },
                            { signOuts++; signed.value = false }, "BR", {},
                            accountProfile = if (signed.value) AccountProfile(person, handle) else null, model = model)
                    }
                }
            }
        }
        return c
    }
    private fun shot(label: String, node: SemanticsNodeInteraction = compose.onNodeWithTag("settings-fixture")) {
        val folder = File(compose.activity.filesDir, "account-settings-gate").apply { mkdirs() }
        File(folder, "$label.png").outputStream().use {
            node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    private fun geometry(c: Context, person: String, action: String, id: String, expected: String?): Unit {
        val density = compose.activity.resources.displayMetrics.density
        val label = compose.onNodeWithText(person).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val element = compose.onNode(hasText(text(c, action)) and hasClickAction()).assertIsDisplayed()
        val button = element.fetchSemanticsNode().boundsInRoot
        val viewport = compose.onNodeWithTag("settings-fixture").fetchSemanticsNode().boundsInRoot
        if (!id.endsWith("-capture")) assertTrue(">=48dp action", button.height / density >= 47.5f)
        assertTrue("inside viewport", button.left >= viewport.left && button.right <= viewport.right + 1)
        assertTrue("name and action must not overlap", !label.overlaps(button))
        val stacked = button.top >= label.bottom - 1
        val rtl = c.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        println("ACCOUNT_GEOMETRY id=$id stacked=$stacked rtl=$rtl identity=$label button=$button viewport=$viewport density=$density")
        File(compose.activity.filesDir, "account-settings-gate").apply { mkdirs() }.let {
            File(it, "$id.txt").writeText("stacked=$stacked rtl=$rtl identity=$label button=$button viewport=$viewport density=$density")
        }
        when (expected) {
            "row" -> { assertFalse(stacked); assertTrue(if (rtl) button.right <= label.left + 1 else button.left >= label.right - 1) }
            "stack-trailing" -> { assertTrue(stacked); assertTrue(if (rtl) button.center.x < viewport.center.x else button.center.x > viewport.center.x) }
        }
        shot(id)
    }
    private fun dialogTitle(c: Context): SemanticsNodeInteraction {
        val title = text(c, "account_logout_title")
        compose.waitUntil(4_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithText(title).assertIsDisplayed()
    }
    @Test fun captureShortSignedInBeforeOrAfter() {
        val c = start()
        geometry(c, name, "ytm_sign_out", "signed-normal-capture", null)
    }
    @Test fun ptNormalSameRowCancelBackAndConfirmOnce() {
        val c = start()
        geometry(c, name, "ytm_sign_out", "signed-normal", "row")
        val logout = text(c, "ytm_sign_out"); val title = text(c, "account_logout_title")
        compose.onNodeWithText(logout).performClick()
        dialogTitle(c)
        compose.onNodeWithText(text(c, "account_logout_body")).assertIsDisplayed()
        shot("confirm-normal", compose.onNode(isDialog()))
        compose.onNodeWithText(text(c, "cancel")).performClick()
        compose.onNodeWithText(name).assertIsDisplayed(); assertEquals(0,signOuts)
        compose.onNodeWithText(logout).performClick()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText(title).assertDoesNotExist(); assertEquals(0,signOuts)
        compose.onNodeWithText(logout).performClick()
        compose.onNode(hasText(logout) and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText(text(c, "ytm_signed_out")).assertIsDisplayed()
        assertEquals(1, signOuts); assertEquals(0, signIns)
    }
    @Test fun ptCompactLongNameFallbackStillConfirms() {
        val c = start(320, 1.75f, person = longName)
        geometry(c, longName, "ytm_sign_out", "signed-compact-long", "stack-trailing")
        compose.onNodeWithText(text(c,"ytm_sign_out")).performClick()
        dialogTitle(c)
        compose.onNodeWithText(text(c,"cancel")).performClick()
        assertEquals(0, signOuts)
    }
    @Test fun rtlCompactLongNameUsesTrailingSide() {
        val person = "نور الموسيقى والأمواج والبحر الأزرق"
        val c = start(320, 1.75f, "ar", person)
        geometry(c, person, "ytm_sign_out", "signed-compact-rtl", "stack-trailing")
        compose.onNodeWithText(text(c, "ytm_sign_out")).performClick()
        dialogTitle(c)
        compose.onNodeWithText(text(c, "cancel")).performClick()
        assertEquals(0, signOuts)
    }
    @Test fun loggedOutCompactNameAndActionRemainVisible() {
        val c = start(320, 1.75f, logged = false)
        geometry(c, "YouTube Music", "ytm_sign_in", "anonymous-compact", null)
        compose.onNodeWithText(text(c, "ytm_signed_out")).assertIsDisplayed()
        compose.onNodeWithText(text(c, "ytm_sign_in")).performClick()
        assertEquals(1, signIns); assertEquals(0, signOuts)
    }
    @Test fun expiredAccountNotHiddenBehindDisabledAutoSync() {
        val c = ctx("pt-BR")
        val config = c.resources.configuration
        compose.setContent {
            CompositionLocalProvider(LocalContext provides c, LocalConfiguration provides config) {
                Text(syncSettingsStatusLabel(false, SyncPhase.SESSION_EXPIRED))
            }
        }
        compose.onNodeWithText(text(c, "sync_status_expired")).assertIsDisplayed()
        compose.onNodeWithText(text(c, "sync_status_paused")).assertDoesNotExist()
    }
}

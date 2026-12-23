package com.wave.music

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.util.Locale
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test

/**
 * Layout sweep: renders the main screens at the widths phones actually ship, one PNG per cell, so
 * the current state can be looked at instead of argued about. It writes screenshots and asserts
 * nothing — the gate that fails on a layout break is [LayoutCoverageTest].
 *
 * The frame is a fixed-size Box, and `LocalConfiguration` is overridden to match it, because the
 * screens read their width from `LocalConfiguration.screenWidthDp`.
 *
 * Ignored on purpose: it is a manual image tool, not a check. Run it explicitly on an emulator
 * resized wider than the widest frame; the command is in docs/PROJECT.md.
 */
@Ignore("ferramenta de captura manual; o portão é LayoutCoverageTest")
class LayoutSweepTest {
    @get:Rule(order = 0) val offline = OfflineCatalogRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private val widths = listOf(320, 360, 384, 411, 432, 448, 480)
    private val screens = listOf("home", "library", "settings", "sources", "updater")

    private data class Frame(val screen: String, val width: Int)

    @Test fun sweep() {
        val activity = compose.activity
        val model = compose.runOnUiThread {
            ViewModelProvider(activity, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    MusicModel(activity.application, AdversarialCatalog) as T
            })[MusicModel::class.java]
        }
        val locale = Locale.forLanguageTag("pt-BR")
        val base = Configuration(activity.resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
        val density = activity.resources.displayMetrics.density
        val frame = mutableStateOf(Frame("home", widths.first()))

        compose.setContent {
            val current by frame
            val height = (current.width * 2.17f).toInt()
            val cfg = remember(current) {
                Configuration(base).apply {
                    screenWidthDp = current.width
                    screenHeightDp = height
                }
            }
            CompositionLocalProvider(
                LocalConfiguration provides cfg,
                LocalDensity provides Density(density, 1f),
                LocalLayoutDirection provides LayoutDirection.Ltr,
                LocalActivityResultRegistryOwner provides activity,
                LocalOnBackPressedDispatcherOwner provides activity
            ) {
                WaveTheme(mode = ThemeMode.Light) {
                    Box(Modifier.size(current.width.dp, height.dp).testTag("sweep-frame")) {
                        when (current.screen) {
                            "home" -> Home(open = {}, play = {}, catalog = AdversarialCatalog)
                            "library" -> {
                                val playback by model.playback.collectAsStateWithLifecycle()
                                Library(model, playback, emptySet(), {})
                            }
                            "settings" -> AppLanguages.Settings(
                                activity = activity,
                                back = {},
                                signedIn = false,
                                signIn = {},
                                signOut = {},
                                market = "BR",
                                selectMarket = {},
                                model = model
                            )
                            "sources" -> AudioSourcesScreen(
                                model = model,
                                back = {},
                                openLocalFiles = {},
                                openYouTubeMusicSource = {},
                                openMuzoData = {}
                            )
                            "updater" -> UpdaterScreen(back = {})
                        }
                    }
                }
            }
        }

        val out = File(activity.getExternalFilesDir(null), "sweep").apply { mkdirs() }
        for (screen in screens) {
            for (width in widths) {
                compose.runOnUiThread { frame.value = Frame(screen, width) }
                compose.waitForIdle()
                File(out, "$screen-$width.png").outputStream().use { stream ->
                    compose.onNodeWithTag("sweep-frame").captureToImage().asAndroidBitmap()
                        .compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }
}

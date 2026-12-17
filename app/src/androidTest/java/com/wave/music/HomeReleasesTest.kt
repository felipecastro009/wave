package com.wave.music

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HomeReleasesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unavailableProviderCanRetryAndOpensOnlyTheRealRelease() {
        val state = mutableStateOf<CatalogResult<Record>>(CatalogResult.Offline)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val record = Record("remote-release", "遠い海 🌊".repeat(35), "", "", ArtKey.Jade)
        var route = ""
        compose.setContent {
            WaveTheme {
                Home(
                    open = { route = it },
                    play = {},
                    sections = listOf(HomeSection.Releases),
                    catalog = Catalog,
                    pilot = true,
                    trending = state.value,
                    retryTrending = { state.value = CatalogResult.Success(listOf(record, record), null) }
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.home_releases_offline)).assertIsDisplayed()
        compose.onNodeWithText(Catalog.records.last().name).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        compose.onNodeWithText(record.name).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("mb-record/remote-release", route) }
    }
}

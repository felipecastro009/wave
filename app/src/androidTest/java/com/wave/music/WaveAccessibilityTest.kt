package com.wave.music

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class WaveAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sectionAndStudioTitlesAreHeadings() {
        compose.setContent {
            WaveTheme {
                Column {
                    SectionTitle("Início")
                    StudioSectionTitle("Estações para você")
                }
            }
        }
        compose.onNodeWithText("Início").assert(isHeading())
        compose.onNodeWithText("Estações para você").assert(isHeading())
    }

    @Test fun shimmerBoxAnnouncesLoadingPolitely() {
        compose.setContent { WaveTheme { ShimmerBox(Modifier.size(48.dp)) } }
        val description = compose.activity.getString(R.string.loading)
        val shimmer = compose.onAllNodes(SemanticsMatcher("all") { true }).fetchSemanticsNodes().first {
            SemanticsProperties.StateDescription in it.config
        }
        assertEquals(description, shimmer.config[SemanticsProperties.StateDescription])
        assertEquals(LiveRegionMode.Polite, shimmer.config[SemanticsProperties.LiveRegion])
    }
}

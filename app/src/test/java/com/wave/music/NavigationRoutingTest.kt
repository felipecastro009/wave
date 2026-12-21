package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationRoutingTest {
    @Test
    fun podcastEpisodeIsScopedToTheSelectedTab() {
        // The episode ID is already Uri-encoded once by PodcastsScreen; routing must not encode it again.
        assertEquals(
            "catalog/1/podcast-episode/ytm%3Aabc%25def",
            tabScopedDestination("podcast-episode/ytm%3Aabc%25def", selectedTab = 1)
        )
    }

    @Test
    fun allCatalogFamiliesKeepTheirExistingScope() {
        for (family in listOf(
            "record", "artist", "popular", "mb-record", "mb-artist", "ytm-playlist",
            "ytm-album", "ytm-artist", "podcasts", "ytm-podcast", "podcast-episode", "track-detail",
            "personal-mix", "station", "genre", "local-playlist"
        )) {
            assertEquals(
                "catalog/1/$family/value",
                tabScopedDestination("$family/value", selectedTab = 1)
            )
        }
    }

    @Test
    fun podcastsRouteIsScopedToSelectedTab() {
        assertEquals("catalog/1/podcasts", tabScopedDestination("podcasts", selectedTab = 1))
        assertEquals("catalog/2/podcasts", tabScopedDestination("podcasts", selectedTab = 2))
    }

    @Test
    fun globalRoutesAreNotRebasedIntoTheCatalog() {
        assertEquals("queue", tabScopedDestination("queue", selectedTab = 2))
        assertEquals("lyrics", tabScopedDestination("lyrics", selectedTab = 2))
        assertEquals("settings", tabScopedDestination("settings", selectedTab = 2))
        assertEquals("listening-insights", tabScopedDestination("listening-insights", selectedTab = 2))
    }
}

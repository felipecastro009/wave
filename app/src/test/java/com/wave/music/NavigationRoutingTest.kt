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

    @Test
    fun aPlaceWithoutAScreenOpensTheTabThatHoldsItAndKeepsItsSurface() {
        // Search is a mode inside the Buscar tab, not a destination: the event still needs the
        // context ("search"), and the label needs a screen the graph actually has. Navigating to the
        // declared route instead is what threw "destination search is unknown to this NavController".
        assertEquals("tab/1", WaveRoute.destinationFor("search"))
        assertEquals(1, WaveRoute.destinationFor("search").substringAfter('/').toIntOrNull())
        // Resolving the destination must not cost the classification the collector reads.
        assertEquals(PlaySurface.SEARCH, surfaceOf("search"))
        assertEquals("search", playOriginOf("search"))
    }

    @Test
    fun aRouteThatHasAScreenOpensItself() {
        // The table of context-only places holds exactly what it should: everything else, including
        // every catalog family and every global destination, navigates to its own route.
        for (family in WaveRoute.tabScopedFamilies) {
            assertEquals("$family/value", WaveRoute.destinationFor("$family/value"))
            assertEquals(family, WaveRoute.destinationFor(family))
        }
        for (target in WaveRoute.globalRoutes) {
            assertEquals(target.route, WaveRoute.destinationFor(target.route))
        }
    }

    @Test
    fun typedWaveRouteRoundTripsAndClassifiesPlayerOverlays() {
        assertEquals(WaveRoute.globalRoutes.size, WaveRoute.globalRoutes.map(WaveRoute::route).toSet().size)
        WaveRoute.globalRoutes.forEach { target ->
            assertEquals(target, WaveRoute.parseGlobal(target.route))
            assertEquals(target.route, WaveRoute.tabScopedDestination(target.route, selectedTab = 1))
        }
        assertEquals(true, WaveRoute.isPlayerOverlay("queue"))
        assertEquals(true, WaveRoute.isPlayerOverlay("lyrics"))
        assertEquals(false, WaveRoute.isPlayerOverlay("settings"))
        assertEquals(false, WaveRoute.isPlayerOverlay("record/123"))
        assertEquals(null, WaveRoute.parseGlobal("unknown-route"))
    }
}

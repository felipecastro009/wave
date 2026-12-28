package com.wave.music

import kotlinx.serialization.Serializable

/**
 * Typed route definitions for global destinations and catalog scoping rules.
 * Route strings stay aligned with existing Navigation back stacks and saveState/restoreState keys.
 */
@Serializable
sealed interface WaveRoute {
    val route: String

    @Serializable data object Settings : WaveRoute { override val route = "settings" }
    @Serializable data object Onboarding : WaveRoute { override val route = "onboarding" }
    @Serializable data object YtmLogin : WaveRoute { override val route = "ytm-login" }
    @Serializable data object ListeningInsights : WaveRoute { override val route = "listening-insights" }
    @Serializable data object LocalFiles : WaveRoute { override val route = "local-files" }
    @Serializable data object DownloadHealth : WaveRoute { override val route = "download-health" }
    @Serializable data object LyricPhraseSearch : WaveRoute { override val route = "lyric-phrase-search" }
    @Serializable data object SmartRadio : WaveRoute { override val route = "smart-radio" }
    @Serializable data object AudioSources : WaveRoute { override val route = "audio-sources" }
    @Serializable data object YouTubeMusicSource : WaveRoute { override val route = "youtube-music-source" }
    @Serializable data object MuzoData : WaveRoute { override val route = "muzo-data" }
    @Serializable data object SoundTransitions : WaveRoute { override val route = "sound-transitions" }
    @Serializable data object Scrobbling : WaveRoute { override val route = "scrobbling" }
    @Serializable data object Updater : WaveRoute { override val route = "updater" }
    @Serializable data object Queue : WaveRoute { override val route = "queue" }
    @Serializable data object Lyrics : WaveRoute { override val route = "lyrics" }
    @Serializable data object Fixture : WaveRoute { override val route = "fixture" }

    companion object {
        val globalRoutes: List<WaveRoute> = listOf(
            Settings, Onboarding, YtmLogin, ListeningInsights, LocalFiles,
            DownloadHealth, LyricPhraseSearch, SmartRadio, AudioSources,
            YouTubeMusicSource, MuzoData, SoundTransitions, Scrobbling, Updater,
            Queue, Lyrics, Fixture
        )

        private val byRoute: Map<String, WaveRoute> = globalRoutes.associateBy(WaveRoute::route)

        val tabScopedFamilies: Set<String> = setOf(
            "record", "artist", "popular", "mb-record", "mb-artist", "local-playlist",
            "ytm-playlist", "ytm-album", "ytm-artist", "podcasts", "ytm-podcast", "podcast-episode",
            "track-detail", "personal-mix", "station", "genre"
        )

        /**
         * Places the event log names that open no screen of their own, and the tab that holds them.
         *
         * `PlayingFrom.route` records *where playback began*, and the event stores it as `surface`;
         * some of those places are a mode inside a tab rather than a destination of their own. Search
         * is one: the listener typed in the Buscar tab, so the label takes them back to that tab.
         * Navigating to the declared route instead would ask the graph for a destination that does
         * not exist, and `NavController.navigate` throws when it cannot find one.
         */
        private val contextTabs: Map<String, String> = mapOf("search" to "tab/1")

        fun parseGlobal(route: String?): WaveRoute? = route?.let(byRoute::get)

        /** The screen a declared route opens: itself, or the tab that holds a context-only place. */
        fun destinationFor(destination: String): String = contextTabs[destination] ?: destination

        fun isPlayerOverlay(destination: String): Boolean {
            val parsed = parseGlobal(destination.substringBefore('/'))
            return parsed == Queue || parsed == Lyrics
        }

        fun tabScopedDestination(destination: String, selectedTab: Int): String =
            if (destination.substringBefore('/') in tabScopedFamilies) "catalog/$selectedTab/$destination"
            else destination
    }
}

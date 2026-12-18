package com.wave.music

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.*
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.Locale
import java.io.File

/** Private before-publication gates. All content here is fictional and all media actions are callbacks. */
class PrivateEditorialGateTest {
    @get:Rule(order=0) val offline = OfflineCatalogRule()
    @get:Rule(order=1) val compose = createAndroidComposeRule<ComponentActivity>()
    private fun mount(lang:String, width:Int, scale:Float, block:@Composable (MusicModel, Context)->Unit):Context {
        val a=compose.activity; require(a.packageName=="com.wave.music.synctest")
        val locale=Locale.forLanguageTag(lang)
        val cfg=Configuration(a.resources.configuration).apply {setLocale(locale);setLayoutDirection(locale)}
        val c=a.createConfigurationContext(cfg);val den=a.resources.displayMetrics.density;lateinit var model:MusicModel
        compose.runOnUiThread {
            model=ViewModelProvider(a, object:androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T:androidx.lifecycle.ViewModel> create(modelClass:Class<T>):T=MusicModel(a.application,AdversarialCatalog) as T
            })[MusicModel::class.java]
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides c,LocalConfiguration provides cfg,LocalDensity provides Density(den,scale),
                androidx.activity.compose.LocalActivityResultRegistryOwner provides a,
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner provides a,
                LocalLayoutDirection provides if(lang=="ar") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                WaveTheme(if(lang=="ar") ThemeMode.Dark else ThemeMode.Light) {
                    Box(Modifier.width(width.dp).fillMaxHeight().testTag("editorial-fixture")) { block(model,c) }
                }
            }
        }
        return c
    }
    private fun shot(name:String){
        val out=File(compose.activity.filesDir,"editorial-gate").apply{mkdirs()}
        File(out,"$name.png").outputStream().use{compose.onNodeWithTag("editorial-fixture").captureToImage()
            .asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
    }
    private fun action(c:Context,key:Int)=compose.onNode(hasText(c.getString(key)) and hasClickAction())
    private fun boundsOK(n:SemanticsNodeInteraction) {
        val a=n.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val root=compose.onNodeWithTag("editorial-fixture").fetchSemanticsNode().boundsInRoot
        assertTrue(a.height>=47.5f*compose.activity.resources.displayMetrics.density)
        assertTrue(a.left>=root.left-1 && a.right<=root.right+1 && a.top>=root.top-1 && a.bottom<=root.bottom+1)
    }
    @Test fun libraryQuerySurvivesDownloadsAndBack() {
        val c=mount("en",384,1f){model,_->Library(model,model.playback.collectAsState().value,emptySet(),{})}
        val q=compose.onNode(hasSetTextAction());boundsOK(action(c,R.string.downloads))
        q.performTextInput("unlikely-test-fixture");q.performImeAction();shot("library-search")
        action(c,R.string.downloads).performClick()
        compose.onNode(hasText(c.getString(R.string.library_empty_downloads)) or hasText(c.getString(R.string.library_empty_downloads_real))).assertExists()
        compose.onNodeWithText(c.resources.getQuantityString(R.plurals.track_count,2,0)).assertDoesNotExist()
        shot("library-downloads-empty");compose.onNodeWithContentDescription(c.getString(R.string.back)).performClick()
        compose.onNode(hasSetTextAction() and hasText("unlikely-test-fixture")).assertIsDisplayed()
        compose.onNodeWithContentDescription(c.getString(R.string.clear_search)).performClick()
        action(c,R.string.albums).performClick();action(c,R.string.albums).assertIsSelected()
        shot("library-filter")
    }
    @Test fun librarySearchFiltersAndDownloadsHaveSeparateAlignedRows() {
        val c=mount("pt-BR",384,1f){m,_->Library(m,m.playback.collectAsState().value,emptySet(),{})}
        val field=compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        val firstFilter=action(c,R.string.filter_all)
        val filter=firstFilter.fetchSemanticsNode().boundsInRoot
        val downloads=action(c,R.string.downloads)
        val shortcut=downloads.fetchSemanticsNode().boundsInRoot
        val d=compose.activity.resources.displayMetrics.density
        val root=compose.onNodeWithTag("editorial-fixture").fetchSemanticsNode().boundsInRoot
        assertTrue("search uses the content width", field.width >= root.width - 49f*d)
        assertTrue("search has a distinct gap before filters", filter.top - field.bottom >= 15f*d)
        assertTrue("downloads is on its own row below filters", shortcut.top > filter.bottom)
        assertEquals("start alignment", field.left, shortcut.left, 2f*d)
        boundsOK(firstFilter)
        boundsOK(downloads)
        firstFilter.assertIsSelected()
        shot("library-audit-pt-BR")
    }
    @Test fun openingPlaylistActionsNeverCreatesOrImportsOnItsOwn() {
        val c=mount("en",384,1f){m,_->Library(m,m.playback.collectAsState().value,emptySet(),{})}
        compose.onNodeWithContentDescription(c.getString(R.string.create_or_import_playlist)).performClick()
        compose.onNodeWithText(c.getString(R.string.create_playlist)).assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText(c.getString(R.string.create_playlist)).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
    }
    @Test fun compactArabicLibraryActionsAreSeparate() {
        val c=mount("ar",320,1.75f){m,_->Library(m,m.playback.collectAsState().value,emptySet(),{})}
        val q=compose.onNode(hasSetTextAction());val d=action(c,R.string.downloads)
        boundsOK(d);assertFalse(q.fetchSemanticsNode().boundsInRoot.overlaps(d.fetchSemanticsNode().boundsInRoot))
        compose.onNodeWithContentDescription(c.getString(R.string.create_or_import_playlist)).assertIsDisplayed()
        shot("library-arabic-compact")
    }
    @Test fun emptyInsightsDoesNotInventMidnightPeak() {
        val c=mount("en",384,1f){m,_->ListeningInsightsScreen(m){}}
        compose.onNodeWithText(c.getString(R.string.insights_no_history_in_period)).assertIsDisplayed()
        compose.onNodeWithText("00h–03h").assertDoesNotExist()
        shot("insights-empty")
    }
    @Test fun localQueueDoesNotPromiseSuggestions() {
        val local=Catalog.tracks.first().copy(id="local:queue-fixture")
        val c=mount("en",384,1f){m,_->
            QueueScreen(m,Playback(listOf(local),phase=PlaybackPhase.Paused)){}
        }
        compose.onNodeWithText(c.getString(R.string.queue_no_upcoming)).assertIsDisplayed()
        compose.onNodeWithText(c.getString(R.string.autoplay_desc)).assertDoesNotExist()
        compose.onNodeWithText(c.getString(R.string.queue_play_similar)).assertDoesNotExist()
        shot("queue-empty-local")
    }
    @Test fun playbackFeedbackReplacesTheQualityBadgeAndClearsOnPause() {
        val state=mutableStateOf(PlaybackPhase.Failed)
        val track=Catalog.tracks.first()
        val c=mount("pt-BR",320,1.75f){m,_->
            ExpressiveProgress(m,Playback(listOf(track),phase=state.value,reconnecting=true),Neutral)
        }
        compose.onNodeWithText(c.getString(R.string.playback_interrupted)).assertIsDisplayed()
        compose.onNodeWithText(c.getString(R.string.reconnecting)).assertDoesNotExist()
        compose.onNodeWithText(c.getString(R.string.simulation).uppercase()).assertDoesNotExist()
        shot("player-failed-pt-large")
        compose.runOnIdle{state.value=PlaybackPhase.Buffering}
        compose.onNodeWithText(c.getString(R.string.reconnecting)).assertIsDisplayed()
        compose.onNodeWithText(c.getString(R.string.playback_interrupted)).assertDoesNotExist()
        shot("player-reconnecting-pt-large")
        compose.runOnIdle{state.value=PlaybackPhase.Paused}
        compose.onNodeWithText(c.getString(R.string.simulation).uppercase()).assertIsDisplayed()
        compose.onNodeWithText(c.getString(R.string.reconnecting)).assertDoesNotExist()
    }
    @Test fun episodeLeadUsesActualRemainingTimeAndFiresOnce() {
        val show=Record("fixture:show","Rádio de testes","","Podcast",ArtKey.Focus)
        val track=Track("fixture:ep","A volta das marés",show,3600,isPodcast=true)
        val progress=PodcastProgress(track.id,track.title,show.id,show.name,"",durationSeconds=3600,fraction=.4f,updatedAtMs=1000L)
        var clicks=0
        val c=mount("pt-BR",320,1.75f){_,_->PodcastEditorialLead(track,progress){clicks++}}
        compose.onNodeWithText(track.title).assertIsDisplayed()
        // Match the UI's elapsed-time utility, not an English or invented formatted duration.
        val remain=((1f-progress.fraction)*progress.durationSeconds).toLong()
        val title=compose.onNodeWithText(track.title).fetchSemanticsNode().boundsInRoot
        val byline=compose.onNodeWithText(show.name).fetchSemanticsNode().boundsInRoot
        assertTrue("episode title precedes the programme",title.bottom<=byline.top+1f)
        compose.onNodeWithText(c.getString(R.string.time_remaining,DateUtils.formatElapsedTime(remain))).assertIsDisplayed()
        compose.onNodeWithText(c.getString(R.string.podcasts_remaining_listened,DateUtils.formatElapsedTime(remain),40)).assertDoesNotExist()
        compose.onNode(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
            androidx.compose.ui.semantics.ProgressBarRangeInfo(0.4f,0f..1f))).assertIsDisplayed()
        val play=action(c,R.string.podcasts_resume);boundsOK(play);shot("podcast-pt-resume-large");play.performClick();assertEquals(1,clicks)
    }
    @Test fun unknownDurationStillExposesActualPodcastProgress() {
        val show=Record("fixture:show","Rádio de testes","","Podcast",ArtKey.Focus)
        val track=Track("fixture:ep","A volta das marés",show,0,isPodcast=true)
        val progress=PodcastProgress(track.id,track.title,show.id,show.name,"",durationSeconds=0,fraction=.4f,updatedAtMs=1000L)
        val c=mount("pt-BR",320,1.75f){_,_->PodcastEditorialLead(track,progress){}}
        compose.onNode(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
            androidx.compose.ui.semantics.ProgressBarRangeInfo(0.4f,0f..1f))).assertIsDisplayed()
        compose.onNodeWithText(c.getString(R.string.podcasts_percent_listened,40)).assertDoesNotExist()
        boundsOK(action(c,R.string.podcasts_resume))
        shot("podcast-progress-unknown-duration")
    }
    @Test fun showWithNoEpisodeOpensCollectionNotPlay() {
        val show=Record("fixture:show","موجات البحر","إذاعة الأمواج","Podcast",ArtKey.Focus)
        var opens=0; val c=mount("ar",320,1.75f){_,_->PodcastEditorialShowLead(show){opens++}}
        compose.onNodeWithText(show.name).assertIsDisplayed();val next=action(c,R.string.open_collection);boundsOK(next)
        shot("podcast-show-rtl");next.performClick();assertEquals(1,opens)
    }
}

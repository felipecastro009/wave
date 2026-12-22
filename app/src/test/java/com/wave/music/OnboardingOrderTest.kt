package com.wave.music

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingOrderTest {
    private val source = MainSource.read("Onboarding.kt")

    @Test fun setupCardsAreThemeRegionQualityThenLanguage() {
        val theme = source.indexOf("// Theme selector (live preview!)")
        val region = source.indexOf("// Catalog region selector (shared picker with Settings)")
        val quality = source.indexOf("// Preferred audio quality selector")
        val language = source.indexOf("// Language selector (immediate switch)")
        assertTrue(theme >= 0 && region > theme && quality > region && language > quality)
        val regionBlock = source.substring(region, quality)
        val qualityBlock = source.substring(quality, language)
        val languageBlock = source.substring(language, source.indexOf("    if (showRegions) RegionPickerSheet", language))
        assertTrue(regionBlock.contains("showRegions = true"))
        assertTrue(regionBlock.contains("onboarding_region_hint"))
        assertTrue(qualityBlock.contains("R.string.audio_sources_quality"))
        assertTrue(languageBlock.contains("AppLanguages.select(activity, tag)"))
        assertFalse("language block must not overwrite the chosen region", languageBlock.contains("pendingMarket"))
        assertFalse(languageBlock.contains("selectMarket"))
        assertTrue(source.contains("if (showRegions) RegionPickerSheet(market, selectMarket) { showRegions = false }"))
    }

    @Test fun marketAndStepStayHoistedAcrossLanguageRecreation() {
        assertTrue(source.contains("var step by rememberSaveable { mutableIntStateOf(0) }"))
        assertTrue(source.contains("var pendingMarket by rememberSaveable"))
        assertTrue(source.contains("pendingMarket = it"))
        assertTrue(source.contains("selectMarket(it)"))
        assertTrue(source.contains("if (step == 1) selectMarket(pendingMarket)"))
        assertTrue(source.contains("activeLang = activeLang"))
    }

    @Test fun pendingMarketKeepsAnExplicitChoiceAndOtherwiseUsesTheSuggestion() {
        assertEquals("BR", onboardingPendingMarket(marketChosen = true, market = "BR", suggested = "US"))
        assertEquals("US", onboardingPendingMarket(marketChosen = false, market = "BR", suggested = "US"))
        assertEquals("PT", onboardingPendingMarket(marketChosen = true, market = "PT", suggested = "BR"))
    }
}

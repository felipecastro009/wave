package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YtRegionTest {
    @Test fun validCatalogRegionWinsOverSystemCountry() = assertEquals("US", YtRegion.resolveGl("US", "PT"))
    @Test fun catalogRegionIsNormalized() = assertEquals("DE", YtRegion.resolveGl(" de ", "PT"))
    @Test fun blankCatalogRegionMeansWorldwideAndUsesSystemCountry() = assertEquals("PT", YtRegion.resolveGl("", "PT"))
    @Test fun invalidCatalogRegionUsesSystemCountry() = assertEquals("PT", YtRegion.resolveGl("ZZ", "PT"))
    @Test fun unsupportedSystemCountryMyanmarFallsBackToBrazil() = assertEquals("BR", YtRegion.resolveGl("", "MM"))
    @Test fun catalogRegionBeatsUnsupportedSystemCountry() = assertEquals("MX", YtRegion.resolveGl("MX", "MM"))
    @Test fun missingSystemCountryFallsBackToBrazil() = assertEquals("BR", YtRegion.resolveGl("", ""))
    @Test fun nullInputsFallBackToBrazil() = assertEquals("BR", YtRegion.resolveGl(null, null))
    @Test fun suggestedMarketUsesSupportedSystemCountry() = assertEquals("PT", YtRegion.suggestedMarket("PT"))
    @Test fun suggestedMarketFallsBackToBrazilForMyanmarAndEmpty() {
        assertEquals("BR", YtRegion.suggestedMarket("MM"))
        assertEquals("BR", YtRegion.suggestedMarket(""))
    }
    @Test fun regionListHasNoMyanmarAndIncludesBrazil() {
        assertFalse("MM" in YTM_REGIONS)
        assertTrue("BR" in YTM_REGIONS)
    }
}

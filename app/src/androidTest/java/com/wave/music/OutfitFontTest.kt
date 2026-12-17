package com.wave.music

import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class OutfitFontTest {
    @Test fun bundledFontAndLicenseAreAvailableOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outfit = context.resources.getFont(R.font.outfit_variable)
        val letters = "áàâãéêíóôõúüçÁÀÂÃÉÊÍÓÔÕÚÜÇ’·−"
        val paint = Paint().apply { typeface = outfit }
        assertTrue(letters.all { paint.hasGlyph(it.toString()) })

        // Exercise the Android variable font renderer with visibly distinct axis values.
        paint.typeface = outfit
        assertTrue(paint.setFontVariationSettings("'wght' 100"))
        assertTrue(paint.setFontVariationSettings("'wght' 900"))

        val license = context.assets.open("licenses/outfit_ofl.txt").bufferedReader().use { it.readText() }
        assertTrue("SIL OPEN FONT LICENSE Version 1.1" in license)
        assertTrue("The Outfit Project Authors" in license)
    }
}

package com.wave.music

import android.content.res.Configuration
import android.graphics.Paint
import android.text.StaticLayout
import android.text.TextPaint
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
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

    @Test fun everyLocaleLoadsAndRendersLoadingWithoutMissingLayout() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outfit = context.resources.getFont(R.font.outfit_variable)
        // Outfit itself covers Latin; non-Latin scripts are expected to resolve via system fallback.
        val tags = listOf(
            "en", "ar", "fil", "bn", "cs", "de", "el", "es", "fa", "fr", "hi", "hu", "id",
            "it", "he", "ja", "ko", "ms", "nl", "pl", "pt", "pt-PT", "ro", "ru", "sv", "th",
            "tr", "uk", "ur", "vi", "zh-CN", "zh-TW"
        )
        assertTrue(tags.size == 32)
        tags.forEach { tag ->
            val locale = Locale.forLanguageTag(tag)
            val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(configuration)
            val text = localized.getString(R.string.loading)
            val paint = TextPaint().apply {
                typeface = outfit
                textLocale = locale
                textSize = 32f
                isAntiAlias = true
            }
            text.codePoints().filter { Character.isLetter(it) }.forEach { cp ->
                assertTrue("$tag missing U+${cp.toString(16)}", paint.hasGlyph(String(Character.toChars(cp))))
            }
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, 1024).build()
            assertTrue("$tag has no rendered line", layout.lineCount > 0)
            assertTrue("$tag has no rendered width", layout.getLineWidth(0) > 0f && layout.getLineEnd(0) == text.length)
        }
    }
}

package com.wave.music

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignedOutSettingsAccessTest {
    private val header = File("src/main/java/com/wave/music/Browse.kt").readText()
        .substringAfter("item(\"home-header\")")
        .substringBefore("item(\"home-mood-chips\")")

    @Test fun homeHeaderAlwaysOpensSettingsEvenWhenSignedOut() {
        assertFalse("Home header must not send a signed-out user to login", "ytm-login" in header)
        assertTrue(header.contains("open(\"settings\")"))
        assertTrue("signed-out entry should be a settings affordance", header.contains("Icons.Default.Settings"))
        assertTrue(header.contains("R.string.settings"))
    }

    @Test fun settingsStillOffersSignInInsideTheScreen() {
        val settings = File("src/main/java/com/wave/music/AppLanguages.kt").readText()
        val account = settings.substringAfter("item(\"account-card\")")
            .substringBefore("val appearanceIdx = nextIndex()")
        assertTrue("sign-in remains available inside Settings", account.contains("if (isSignedIn) signOut() else signIn()"))
        assertTrue(account.contains("R.string.ytm_sign_in"))
    }
}

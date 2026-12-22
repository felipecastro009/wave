package com.wave.music

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignedOutSettingsAccessTest {
    private val header = MainSource.read("Browse.kt")
        .substringAfter("item(\"home-header\")")
        .substringBefore("item(\"home-mood-chips\")")

    @Test fun homeHeaderAlwaysOpensSettingsEvenWhenSignedOut() {
        assertFalse("Home header must not send a signed-out user to login", "ytm-login" in header)
        assertTrue(header.contains("open(\"settings\")"))
        assertTrue("signed-out entry should be a settings affordance", header.contains("Icons.Default.Settings"))
        assertTrue(header.contains("R.string.settings"))
    }

    @Test fun settingsStillOffersSignInInsideTheScreen() {
        val settings = MainSource.read("AppLanguages.kt")
        val account = settings.substringAfter("item(\"account-card\")")
            .substringBefore("val appearanceIdx = nextIndex()")
        // Wiring guard only; SettingsAccountGateTest clicks the real rendered anonymous CTA.
        val component = MainSource.read("SettingsAccountIdentity.kt")
        assertTrue(account.contains("SettingsAccountIdentity("))
        assertTrue(account.contains("signIn = signIn, signOut = signOut"))
        assertTrue(component.contains("if (signedIn) confirming = true else signIn()"))
        assertTrue(component.contains("R.string.ytm_sign_in"))
    }
}

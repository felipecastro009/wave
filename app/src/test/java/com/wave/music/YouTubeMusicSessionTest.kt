package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Fake storage only: no Keystore, no WebView, no network. Cookie strings are synthetic placeholders.
class YouTubeMusicSessionTest {
    private class FakeStore(var value: String? = null) : SessionStore {
        override fun read() = value
        override fun write(cookie: String) { value = cookie }
        override fun clear() { value = null }
    }

    @Test fun detectsSessionByCookieNameOnly() {
        assertTrue(hasYtmSession("PREF=a; SAPISID=placeholder"))
        assertTrue(hasYtmSession("__Secure-3PAPISID=placeholder"))
        assertFalse(hasYtmSession("PREF=SAPISID=x; HSID=y"))
        assertFalse(hasYtmSession(null))
    }

    @Test fun signInKeepsOnlySignedInSessions() {
        val store = FakeStore()
        val session = YouTubeMusicSession(store)
        assertFalse(session.signIn("PREF=a"))
        assertNull(store.value)
        assertFalse(session.signedIn.value)
        assertTrue(session.signIn("SAPISID=placeholder"))
        assertEquals("SAPISID=placeholder", store.value)
        assertEquals("SAPISID=placeholder", session.cookie())
        assertTrue(session.signedIn.value)
    }

    @Test fun restoresStoredSessionAndSignOutClearsStoreAndWebCookies() {
        var webCleared = false
        var loggedOut: String? = null
        val store = FakeStore("SAPISID=placeholder")
        val session = YouTubeMusicSession(store, { webCleared = true }, { loggedOut = it })
        assertTrue(session.signedIn.value)
        session.signOut()
        assertNull(store.value)
        assertNull(session.cookie())
        assertFalse(session.signedIn.value)
        assertTrue(webCleared)
        Thread.sleep(200)
        assertEquals("SAPISID=placeholder", loggedOut)
    }

    @Test fun loginAllowlistAcceptsOnlySignInHosts() {
        listOf(
            "https://accounts.google.com/v3/signin", "https://accounts.youtube.com/accounts/SetSID",
            "https://music.youtube.com/", "https://www.youtube.com/", "https://accounts.google.de/x",
            "https://accounts.google.com.br/x", "https://www.google.com/recaptcha/enterprise/anchor"
        ).forEach { assertTrue(it, isAllowedLoginUrl(it)) }
        listOf(
            "http://accounts.google.com/", "https://sites.google.com/x", "https://evil.youtube.com/",
            "https://accounts.google.com.evil.com/", "https://evilaccounts.google.com/", "https://www.google.com/search",
            "https://accounts.google.com@evil.com/", "https://youtube.com.evil.com/", "javascript:alert(1)", "not a url"
        ).forEach { assertFalse(it, isAllowedLoginUrl(it)) }
    }

    @Test fun unreadableStoreStaysAnonymous() {
        val store = object : SessionStore {
            override fun read(): String = error("corrupt")
            override fun write(cookie: String) {}
            override fun clear() {}
        }
        assertNull(YouTubeMusicSession(store).cookie())
    }

    @Test fun deferredSessionLoadsTheStoredSessionOffTheConstructionPath() = runBlocking {
        val store = FakeStore("SAPISID=deferred")
        val session = YouTubeMusicSession(store, deferLoad = true)
        assertFalse(session.signedIn.value)
        assertNull(session.cookie())
        assertEquals("anonymous", session.cacheScope)
        session.loadDeferred()
        assertTrue(session.signedIn.value)
        assertEquals("SAPISID=deferred", session.cookie())
        assertFalse("anonymous", session.cacheScope == "anonymous")
    }

    @Test fun signInWhileDeferredLoadIsPendingWins() = runBlocking {
        val store = FakeStore("SAPISID=old")
        val session = YouTubeMusicSession(store, deferLoad = true)
        assertTrue(session.signIn("SAPISID=new"))
        session.loadDeferred()
        assertEquals("SAPISID=new", session.cookie())
        assertTrue(session.signedIn.value)
    }

    @Test fun signOutWhileDeferredLoadIsPendingWins() = runBlocking {
        val store = FakeStore("SAPISID=old")
        val session = YouTubeMusicSession(store, deferLoad = true)
        session.signOut()
        session.loadDeferred()
        assertNull(session.cookie())
        assertFalse(session.signedIn.value)
    }

    @Test fun sapisidHashFormat() {
        assertNull(sapisidHash("PREF=a", "https://www.youtube.com", 1))
        val hash = sapisidHash("SAPISID=placeholder", "https://www.youtube.com", 1700000000)!!
        assertTrue(hash.matches(Regex("SAPISIDHASH 1700000000_[0-9a-f]{40}")))
    }

    @Test fun loginFlagFollowsDebugAndPilot() {
        assertEquals(BuildConfig.DEBUG && BuildConfig.YTM_PILOT, youTubeMusicLogin)
    }
}

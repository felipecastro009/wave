package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncAuthorizationTest {
    private class MemoryStore(
        private var header: String? = null,
        private var scope: String? = null,
        private var verified: Boolean = true
    ) : SessionStore {
        override fun read() = header
        override fun readScope() = scope
        override fun write(cookie: String) { header = cookie }
        override fun writeScope(scope: String) { this.scope = scope }
        override fun clear() { header = null; scope = null }
        override fun readOwned(): StoredYtmSession? = header?.let { StoredYtmSession(it, scope, verified) }
        override fun writeOwned(cookie: String, scope: String) {
            header = cookie
            this.scope = scope
            verified = true
        }
    }

    @Test fun onlyCurrentAuthorizationCanSubmitAndTransitionsCancelOldClaims() {
        var next = 0
        val owner = YouTubeMusicSession(MemoryStore(), serverLogout = {}, newScope = { "scope-" + ++next })
        assertTrue(owner.signIn("SAPISID=fixture-one"))
        val first = requireNotNull(owner.syncAuthorization())
        assertEquals("scope-1", first.accountScope)
        val client = OkHttpClient()
        val request = Request.Builder().url("https://fixtures.invalid/never-dispatched").build()
        val claimed = client.newCall(request)
        var submits = 0
        owner.dispatchSync(first, claimed) { submits++ }
        owner.onScopeChanged = { assertNull(owner.syncAuthorization()) }
        assertTrue(owner.signIn("SAPISID=fixture-two"))
        val second = requireNotNull(owner.syncAuthorization())
        assertNotSame(first, second)
        assertEquals("scope-2", second.accountScope)
        assertTrue(claimed.isCanceled())
        assertThrows(SyncAuthorizationChanged::class.java) {
            owner.dispatchSync(first, client.newCall(request)) { submits++ }
        }
        assertEquals(1, submits)
    }

    @Test fun aRowWaitingOnStorageCannotAcquireANewAuthorization() = runBlocking {
        var next = 0
        val owner = YouTubeMusicSession(MemoryStore(), serverLogout = {}, newScope = { "scope-" + ++next })
        assertTrue(owner.signIn("SAPISID=fixture-first"))
        val grant = requireNotNull(owner.syncAuthorization())
        val readStarted = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val selected = async {
            selectOwnedSyncRow(grant, { owner.syncAuthorization() === grant }) { scope ->
                readStarted.complete(Unit)
                resume.await()
                SyncOutboxRow(accountScope = scope, kind = SyncKind.ARTIST, createdAtMs = 1L)
            }
        }
        readStarted.await()
        assertTrue(owner.signIn("SAPISID=fixture-second"))
        resume.complete(Unit)
        assertNull(selected.await())
    }

    @Test fun legacyUnverifiedDiskPairKeepsPlaybackButCannotAuthorizeOutbox() {
        val owner = YouTubeMusicSession(MemoryStore("SAPISID=fixture", "old-scope", verified = false), serverLogout = {})
        assertTrue(owner.signedIn.value)
        assertEquals("old-scope", owner.cacheScope)
        assertNull(owner.syncAuthorization())
    }

    @Test fun onlyIdempotentKindsCanRetryAnUncertainMutationAutomatically() {
        assertTrue(needsHoldAfterUncertainMutation(SyncKind.HISTORY))
        assertTrue(needsHoldAfterUncertainMutation(SyncKind.PLAYLIST_DELETE))
        assertTrue(needsHoldAfterUncertainMutation(SyncKind.PLAYLIST_SYNC))
        assertFalse(needsHoldAfterUncertainMutation(SyncKind.LIKE))
        assertFalse(needsHoldAfterUncertainMutation(SyncKind.ALBUM))
        assertFalse(needsHoldAfterUncertainMutation(SyncKind.ARTIST))
        val gate = SyncSingleDispatch()
        assertTrue(gate.acquire())
        assertFalse(gate.acquire())
    }

    @Test fun playlistReadsAndDeletionRequireDurableMatchingOwnership() {
        val link = PlaylistSyncRow(17, "remote-fixture", "scope-owner", PlaylistOwnership.OWNED)
        val row = SyncOutboxRow(accountScope = "scope-owner", kind = SyncKind.PLAYLIST_DELETE,
            localPlaylistId = 17, remotePlaylistId = "remote-fixture", createdAtMs = 12L)
        assertTrue(ownsSyncPlaylist(row, link))
        assertTrue(canDeleteSyncPlaylist(row, link))
        assertFalse(ownsSyncPlaylist(row.copy(accountScope = "scope-other"), link))
        assertFalse(canDeleteSyncPlaylist(row.copy(accountScope = "scope-other"), link))
        assertFalse(canDeleteSyncPlaylist(row, link.copy(ownership = PlaylistOwnership.SAVED)))
        assertFalse(canDeleteSyncPlaylist(row, link.copy(remotePlaylistId = "unrelated")))
        assertFalse(canDeleteSyncPlaylist(row.copy(remotePlaylistId = null), link))
    }
}

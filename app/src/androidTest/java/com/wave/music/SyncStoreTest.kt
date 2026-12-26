package com.wave.music

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncStoreTest {
    @Test fun outboxCoalescesLastIntentAndPersistsAcrossDatabaseReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "sync-store-test-${System.nanoTime()}.db"
        val first = SyncOutboxRow(
            accountScope = "test-scope",
            kind = SyncKind.LIKE,
            targetId = "video-1",
            value = "true",
            createdAtMs = 1_000L
        )
        val db = Room.databaseBuilder(context, LocalLibrary::class.java, name).build()
        try {
            val dao = db.syncDao()
            dao.insertOutbox(first)
            dao.cancelPending("test-scope", SyncKind.LIKE, "video-1")
            dao.insertOutbox(first.copy(value = "false", createdAtMs = 1_001L))
            assertEquals(1, dao.countPending("test-scope"))
            assertEquals("false", dao.pendingFor("test-scope", SyncKind.LIKE, "video-1")?.value)
            val due = dao.nextDue("test-scope", 1_002L)
            assertEquals("false", due?.value)
            dao.putMeta(SyncMetaRow("test-scope", lastSuccessAtMs = 1_003L))
        } finally {
            db.close()
        }
        val reopened = Room.databaseBuilder(context, LocalLibrary::class.java, name).build()
        try {
            val row = reopened.syncDao().nextDue("test-scope", 1_004L)
            assertEquals("false", row?.value)
            assertEquals(1_003L, reopened.syncDao().meta("test-scope")?.lastSuccessAtMs)
        } finally {
            reopened.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun legacyUpgradeKeepsPlaybackSessionAndShowsReauthorizationWithoutMovingLinks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        val child = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        try {
            val dao = db.syncDao()
            val store = object : SessionStore {
                override fun read(): String = "SAPISID=legacy-fixture"
                override fun readScope(): String = "old-scope"
                override fun readOwned() = StoredYtmSession(read(), readScope(), false)
                override fun write(cookie: String) = Unit
                override fun clear() = Unit
            }
            val owner = YouTubeMusicSession(store, serverLogout = {}, newScope = { "new-scope" })
            assertTrue(owner.signedIn.value)
            assertEquals("SAPISID=legacy-fixture", owner.cookie())
            assertNull(owner.syncAuthorization())
            val forbidNetwork = okhttp3.OkHttpClient.Builder().addInterceptor {
                throw AssertionError("No request is permitted in this fixture")
            }.build()
            val sync = SyncController(child, dao, owner.cacheScopeFlow, owner.signedIn,
                session = owner, historyEnabled = { false }, networkAllowed = { true }, syncHttp = forbidNetwork)
            assertEquals(SyncPhase.REAUTH_REQUIRED, kotlinx.coroutines.withTimeout(2_000L) {
                sync.status.first { it.phase == SyncPhase.REAUTH_REQUIRED }
            }.phase)
            val id = dao.insertPlaylist(LocalPlaylist(name = "legacy-local"))
            val link = PlaylistSyncRow(id, "legacy-remote", "old-scope", PlaylistOwnership.OWNED)
            dao.putLink(link)
            val row = dao.insertOutbox(SyncOutboxRow(accountScope = "old-scope", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = id, createdAtMs = 1L))
            sync.drainDue()
            assertEquals(SyncState.PENDING, dao.outboxById(row)?.state)
            assertTrue(owner.signIn("SAPISID=reauth-fixture"))
            assertEquals("new-scope", requireNotNull(owner.syncAuthorization()).accountScope)
            sync.reconcileLocalPlaylists()
            sync.drainDue()
            assertEquals(0, dao.countPending("new-scope"))
            assertEquals(link, dao.link(id))
            assertEquals(SyncState.PENDING, dao.outboxById(row)?.state)
        } finally {
            child.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            db.close()
        }
    }

    @Test fun foreignPlaylistOperationsCannotDispatchOrRewriteOwnership() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            val provider = object : SessionStore {
                override fun read(): String? = null
                override fun write(cookie: String) = Unit
                override fun clear() = Unit
            }
            val owner = YouTubeMusicSession(provider, serverLogout = {}, newScope = { "scope-other" })
            assertTrue(owner.signIn("SAPISID=local-fixture"))
            var dispatches = 0
            val forbidden = okhttp3.OkHttpClient.Builder().addInterceptor {
                dispatches++
                throw java.io.IOException("Fixture prevents all network")
            }.build()
            val child = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
            try {
                val sync = SyncController(child, dao, owner.cacheScopeFlow, owner.signedIn,
                    session = owner, historyEnabled = { false }, networkAllowed = { true }, syncHttp = forbidden)
                val id = dao.insertPlaylist(LocalPlaylist(name = "local-fixture"))
                val link = PlaylistSyncRow(id, "remote-fixture", "scope-owner", PlaylistOwnership.OWNED)
                dao.putLink(link)
                assertFalse(sync.ensureLocalPlaylistLinked(id))
                assertFalse(sync.syncPlaylist(id, force = "remote"))
                sync.resolveConflict(id, "both")
                sync.reconcileLocalPlaylists()
                sync.unlinkPlaylist(id)
                sync.deleteLocalPlaylist(id, deleteRemote = true)
                assertEquals(0, dao.countPending("scope-other"))
                for (kind in listOf(SyncKind.PLAYLIST_SYNC, SyncKind.PLAYLIST_DELETE)) {
                    val row = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-other", kind = kind,
                        localPlaylistId = id, remotePlaylistId = link.remotePlaylistId, createdAtMs = 1L))
                    sync.drainDue()
                    assertEquals(SyncState.FAILED, dao.outboxById(row)?.state)
                    sync.retryFailed()
                    assertEquals(SyncState.FAILED, dao.outboxById(row)?.state)
                }
                assertEquals(link, dao.link(id))
                assertEquals("local-fixture", dao.playlist(id)?.name)
                assertEquals(0, dispatches)
            } finally {
                child.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        } finally {
            db.close()
        }
    }

    @Test fun recreatedControllerQuarantinesOrphanedPlaylistClaimBeforeReconciling() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        val child = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        try {
            val dao = db.syncDao()
            val store = object : SessionStore {
                override fun read(): String? = null
                override fun write(cookie: String) = Unit
                override fun clear() = Unit
            }
            val owner = YouTubeMusicSession(store, serverLogout = {}, newScope = { "recreated-fixture" })
            assertTrue(owner.signIn("SAPISID=recovered-local-fixture"))
            val local = dao.insertPlaylist(LocalPlaylist(name = "existing-fixture"))
            val link = PlaylistSyncRow(local, "fixture-only", owner.cacheScope, PlaylistOwnership.OWNED)
            dao.putLink(link)
            val orphan = dao.insertOutbox(SyncOutboxRow(accountScope = owner.cacheScope,
                kind = SyncKind.PLAYLIST_SYNC, targetId = local.toString(), localPlaylistId = local,
                remotePlaylistId = link.remotePlaylistId, createdAtMs = 1L,
                state = SyncState.INFLIGHT, attempt = 1))
            var transportAttempts = 0
            val closedTransport = okhttp3.OkHttpClient.Builder().addInterceptor {
                transportAttempts++
                throw java.io.IOException("Synthetic interceptor cannot open a socket")
            }.build()
            val resumed = SyncController(child, dao, owner.cacheScopeFlow, owner.signedIn, session = owner,
                historyEnabled = { false }, networkAllowed = { true }, syncHttp = closedTransport)
            resumed.reconcileLocalPlaylists()
            // Fail before even trying the synthetic drainer if reconciliation made a duplicate.
            assertEquals(1, dao.countPending(owner.cacheScope))
            resumed.drainDue()
            resumed.retryFailed()
            assertEquals(SyncState.HELD, dao.outboxById(orphan)?.state)
            assertEquals(SYNC_RESULT_UNKNOWN, dao.outboxById(orphan)?.lastError)
            assertTrue(dao.hasSafetyHold(owner.cacheScope, local, ""))
            // The hold marks the link as well: the playlist screen reads the link, and without the
            // mark a held playlist looked healthy while every write to it was being refused.
            assertEquals(link.copy(lastError = SYNC_RESULT_UNKNOWN), dao.link(local))
            assertEquals(0, transportAttempts)
        } finally {
            child.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            db.close()
        }
    }

    @Test fun uncertainMutationHoldSurvivesBulkRetryAndAutomaticCoalescing() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            val playlist = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = 42, createdAtMs = 1, state = SyncState.HELD, lastError = SYNC_RESULT_UNKNOWN))
            val history = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture", kind = SyncKind.HISTORY,
                targetId = "event-fixture", createdAtMs = 2, state = SyncState.HELD, lastError = SYNC_AUTHORIZATION_INTERRUPTED))
            dao.retryAll("scope-fixture", 99)
            dao.cancelPlaylistSync("scope-fixture", 42)
            dao.clearPlaylistSync("scope-fixture", 42)
            dao.cancelKind("scope-fixture", SyncKind.HISTORY)
            assertEquals(SyncState.HELD, dao.outboxById(playlist)?.state)
            assertEquals(SyncState.HELD, dao.outboxById(history)?.state)
            assertTrue(dao.hasSafetyHold("scope-fixture", 42, ""))
            assertTrue(dao.hasSafetyHold("scope-fixture", 0, "event-fixture"))
            assertFalse(dao.hasSafetyHold("other-scope", 42, ""))
            assertNull(dao.nextDue("scope-fixture", 100))
        } finally {
            db.close()
        }
    }

    /**
     * The mark is a function of the rows, and of nothing else.
     *
     * Written by hand in seven places, it could disagree with the rows it described — which is how a
     * resolved conflict put its own banner back, one recovery pass later.
     */
    @Test fun theMarkIsWhatTheRowsSayAndStaysInsideItsAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            dao.putLink(PlaylistSyncRow(localPlaylistId = 42, accountScope = "scope-a"))
            val hold = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-a", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = 42, createdAtMs = 1, state = SyncState.HELD, lastError = SYNC_RESULT_UNKNOWN))

            dao.restateMark("scope-a", 42)
            assertEquals(SYNC_RESULT_UNKNOWN, dao.link(42)?.lastError)
            // The same local playlist seen from another account cannot touch this one's notice.
            dao.restateMark("scope-b", 42)
            assertEquals(SYNC_RESULT_UNKNOWN, dao.link(42)?.lastError)
            // Deriving twice is the same as deriving once: the value comes from the rows.
            dao.restateMark("scope-a", 42)
            assertEquals(SYNC_RESULT_UNKNOWN, dao.link(42)?.lastError)
            // A row held by an older build never wrote the mark; the recovery has to find it.
            dao.putLink(dao.link(42)!!.copy(lastError = null))
            assertEquals(listOf(42L), dao.marksToRestate("scope-a"))
            assertTrue(dao.marksToRestate("scope-b").isEmpty())

            // A question is weaker than a hold: while the hold exists the mark names the hold.
            dao.insertOutbox(SyncOutboxRow(accountScope = "scope-a", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = 42, createdAtMs = 2, state = SyncState.CONFLICT,
                lastError = SyncState.CONFLICT,
                value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b")))))
            dao.restateMark("scope-a", 42)
            assertEquals(SYNC_RESULT_UNKNOWN, dao.link(42)?.lastError)

            // The hold goes; the question that remains is what the screen must show.
            dao.releasePlaylistHold("scope-a", 42)
            dao.restateMark("scope-a", 42)
            assertEquals(SyncState.CONFLICT, dao.link(42)?.lastError)

            // And with the question answered, there is nothing left to say.
            dao.deleteConflictReference("scope-a", 42)
            dao.restateMark("scope-a", 42)
            assertNull(dao.link(42)?.lastError)
            assertNull(dao.outboxById(hold))
        } finally {
            db.close()
        }
    }

    @Test fun theVersionFiveQueueIsSeparatedIntoHoldsAndQuestions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            // Rows as version 5 wrote them: a hold and a question both in state CONFLICT, and a
            // question with no yardstick — the state that opened the dialog with every answer dead.
            val hold = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 42, createdAtMs = 1,
                state = SyncState.CONFLICT, lastError = SYNC_RESULT_UNKNOWN))
            val withoutReference = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 43, createdAtMs = 2,
                state = SyncState.CONFLICT, lastError = SyncState.CONFLICT))
            val question = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 44, createdAtMs = 3,
                state = SyncState.CONFLICT, lastError = SyncState.CONFLICT,
                value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b")))))

            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalLibrary.MIGRATION_5_6.migrate(db.openHelper.writableDatabase)
            }

            assertEquals("o hold ganha estado próprio", SyncState.HELD, dao.outboxById(hold)?.state)
            assertEquals(
                "conflito sem régua vira passada a refazer, não pergunta",
                SyncState.RETRY, dao.outboxById(withoutReference)?.state
            )
            assertEquals(
                "a pergunta com régua não é tocada",
                SyncState.CONFLICT, dao.outboxById(question)?.state
            )
        } finally {
            db.close()
        }
    }

    @Test fun aVersionFiveHoldIsAHoldWhateverItCarries() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            // `holdClaim` in version 5 was `row.copy(state = CONFLICT, lastError = reason)`: it kept
            // the value the row already carried. So a hold about a decision already taken, and a
            // history hold — whose value is the video id — look exactly like this.
            val forcedChoice = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 51, createdAtMs = 1,
                state = SyncState.CONFLICT, lastError = SYNC_RESULT_UNKNOWN,
                value = encodeChoice(PLAYLIST_FORCE_LOCAL, ChoiceReference("Mix", listOf("A" to "s-a")))))
            val history = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.HISTORY, targetId = "vid1", createdAtMs = 2,
                state = SyncState.CONFLICT, lastError = "AUTHORIZATION_INTERRUPTED", value = "vid1"))
            dao.putLink(PlaylistSyncRow(localPlaylistId = 51, accountScope = "scope-fixture",
                remotePlaylistId = "PL1", ownership = PlaylistOwnership.OWNED, baseName = "Mix",
                lastError = SYNC_RESULT_UNKNOWN))
            dao.putLink(PlaylistSyncRow(localPlaylistId = 52, accountScope = "scope-fixture",
                remotePlaylistId = "PL2", ownership = PlaylistOwnership.OWNED, baseName = "Outra",
                lastError = SyncState.CONFLICT))

            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalLibrary.MIGRATION_5_6.migrate(db.openHelper.writableDatabase)
            }

            // A hold that stayed CONFLICT is not a hold for any version 6 query, which all ask for
            // HELD: the playlist would be synchronized over an unknown write, and the history send
            // repeated.
            assertEquals(SyncState.HELD, dao.outboxById(forcedChoice)?.state)
            assertEquals(SyncState.HELD, dao.outboxById(history)?.state)
            assertTrue(dao.hasSafetyHold("scope-fixture", 51, ""))
            assertTrue(dao.hasSafetyHold("scope-fixture", 0, "vid1"))
            // The mark follows the rows. 51 still has a hold row; 52 has none, so its mark is stale.
            assertEquals(SYNC_RESULT_UNKNOWN, dao.link(51)?.lastError)
            assertNull(dao.link(52)?.lastError)
        } finally {
            db.close()
        }
    }

    @Test fun aHoldAndAQuestionAreDifferentStates() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            dao.putLink(PlaylistSyncRow(localPlaylistId = 42, accountScope = "scope-fixture",
                remotePlaylistId = "PL1", ownership = PlaylistOwnership.OWNED, baseName = "Mix"))
            dao.putLink(PlaylistSyncRow(localPlaylistId = 43, accountScope = "scope-fixture",
                remotePlaylistId = "PL2", ownership = PlaylistOwnership.OWNED, baseName = "Outra"))
            // An interrupted write: nobody is being asked anything.
            val hold = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 42, createdAtMs = 1,
                state = SyncState.HELD, lastError = SYNC_RESULT_UNKNOWN))
            // A question: it carries the account state it was asked about.
            val question = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 43, createdAtMs = 2,
                state = SyncState.CONFLICT, lastError = SyncState.CONFLICT,
                value = encodeChoice(CHOICE_PENDING, ChoiceReference("Outra", listOf("B" to "s-b")))))

            // Written as the same state, the two rows were indistinguishable to every query that
            // read `state`, and each caller that needed to tell them apart did it differently.
            assertEquals("o hold não é uma pergunta", null, dao.playlistSyncValue("scope-fixture", 42))
            assertEquals(
                "a pergunta continua legível",
                listOf("B" to "s-b"),
                conflictReference(dao.playlistSyncValue("scope-fixture", 43))?.entries
            )
            // The recovery pass recomputes every link with anything to say, and the recomputation
            // reads the rows: it re-marks the unmarked question and keeps the hold as a hold,
            // because a hold is not a conflict and looking for one cannot find it.
            assertEquals(setOf(42L, 43L), dao.marksToRestate("scope-fixture").toSet())
            // And the two release paths stay inside their own state.
            assertEquals(1, dao.releasePlaylistHold("scope-fixture", 42))
            assertEquals("soltar o hold não pode apagar a pergunta", question, dao.outboxById(question)?.id)
            dao.deleteConflictReference("scope-fixture", 42)
            assertEquals("apagar a pergunta de 42 não pode tocar a de 43",
                SyncState.CONFLICT, dao.outboxById(question)?.state)
            dao.deleteConflictReference("scope-fixture", 43)
            assertNull(dao.outboxById(question))
            assertNull(dao.outboxById(hold))
        } finally {
            db.close()
        }
    }

    @Test fun aLocalEditDropsTheQueuedChoiceAndLeavesTheHoldAlone() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            val chosen = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = 42, value = PLAYLIST_FORCE_REMOTE, createdAtMs = 1, state = SyncState.RETRY))
            // `holdClaim` keeps whatever value the row carried, so a held row can also have a choice
            // in it. It is an interrupted write, not a queued decision, and must survive the edit.
            val heldWithChoice = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 43, value = PLAYLIST_FORCE_LOCAL,
                createdAtMs = 2, state = SyncState.HELD, lastError = SYNC_RESULT_UNKNOWN))
            // An edit after the choice replaces it; a hold is not a choice and stays.
            assertEquals(1, dao.cancelChosenPlaylistSync(42))
            assertNull(dao.outboxById(chosen))
            assertEquals(SyncState.HELD, dao.outboxById(heldWithChoice)?.state)
            assertEquals(0, dao.cancelChosenPlaylistSync(43))
            // No account filter: the row belongs to this playlist, which has one owner, and the edit
            // may arrive before the session is restored.
            val otherAccount = dao.insertOutbox(SyncOutboxRow(accountScope = "other-scope", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = 44, value = PLAYLIST_FORCE_REMOTE, createdAtMs = 3, state = SyncState.RETRY))
            assertEquals(1, dao.cancelChosenPlaylistSync(44))
            assertNull(dao.outboxById(otherAccount))
        } finally {
            db.close()
        }
    }

    @Test fun unlinkingLandsTombstoneHoldAndQueueTogether() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            dao.putLink(PlaylistSyncRow(localPlaylistId = 42, accountScope = "scope-fixture",
                ownership = PlaylistOwnership.OWNED))
            dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = 42, createdAtMs = 1, state = SyncState.HELD, lastError = SYNC_RESULT_UNKNOWN))
            dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture", kind = SyncKind.PLAYLIST_SYNC,
                targetId = "42", localPlaylistId = 42, value = PLAYLIST_FORCE_LOCAL, createdAtMs = 2,
                state = SyncState.RETRY))
            // Unlinking used to be three writes. A death between releasing the hold and disabling the
            // link left it enabled, with no remote id and no hold, and the next reconciliation queued
            // the create again — a second copy of a playlist the account already had.
            val link = dao.link(42)!!
            dao.disablePlaylistSync("scope-fixture", link.copy(baseName = "Mix", baseLocal = "[]", baseRemote = "[]"))
            val after = dao.link(42)!!
            assertFalse(after.syncEnabled)
            assertNull(after.remotePlaylistId)
            assertNull(after.lastError)
            assertFalse(dao.hasSafetyHold("scope-fixture", 42, ""))
            assertFalse(dao.hasPlaylistSyncHold("scope-fixture", 42))
            assertNull(dao.pendingFor("scope-fixture", SyncKind.PLAYLIST_SYNC, "42"))
            // The queue is empty, not merely unreadable by that one lookup: a leftover row would come
            // back as soon as its delay expired, which is how a disabled link could sync again.
            assertEquals(0, dao.pendingCount("scope-fixture").first())
            assertNull(dao.playlistSyncValue("scope-fixture", 42))
        } finally {
            db.close()
        }
    }

    @Test fun unlinkingDropsAConflictReferenceTooSoItCannotComeBack() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            dao.putLink(PlaylistSyncRow(localPlaylistId = 42, accountScope = "scope-fixture",
                remotePlaylistId = "PL1", ownership = PlaylistOwnership.OWNED, baseName = "Mix"))
            val reference = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, targetId = "42", localPlaylistId = 42, createdAtMs = 2,
                state = SyncState.CONFLICT, lastError = SyncState.CONFLICT,
                value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b")))))

            dao.disablePlaylistSync("scope-fixture", dao.link(42)!!.copy(baseName = "Mix"))

            // Cancellation keeps the reference on purpose — it is the yardstick of a question still
            // on screen. Past an unlink there is no question: the recovery pass re-marked the
            // disabled link as a conflict and the screen offered an answer the engine then refused.
            assertNull("a referência não pode sobreviver ao desvincular", dao.outboxById(reference))
            assertEquals(0, dao.pendingCount("scope-fixture").first())
            assertNull(dao.playlistSyncValue("scope-fixture", 42))
        } finally {
            db.close()
        }
    }

    @Test fun aQueuedDecisionIsDroppedAndAConflictReferenceIsKept() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            // A queued decision has lastError NULL. Written as the negation of a condition, the
            // delete predicate became NULL for exactly these rows and kept every decision it was
            // meant to drop — so two opposite answers stayed queued and the oldest one ran first.
            val decision = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, targetId = "42", localPlaylistId = 42,
                value = PLAYLIST_FORCE_LOCAL, createdAtMs = 1, state = SyncState.RETRY))
            val reference = dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture",
                kind = SyncKind.PLAYLIST_SYNC, targetId = "42", localPlaylistId = 42, createdAtMs = 2,
                state = SyncState.CONFLICT, lastError = SyncState.CONFLICT,
                value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b")))))

            dao.cancelPlaylistSync("scope-fixture", 42)

            assertNull("a decisão precisa sair", dao.outboxById(decision))
            assertEquals("a referência do conflito precisa ficar", reference, dao.outboxById(reference)?.id)
        } finally {
            db.close()
        }
    }

    @Test fun anInterruptedCreateIsTheOnlyHoldThatStopsTheRetry() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture", kind = SyncKind.PLAYLIST_SYNC,
                localPlaylistId = 42, createdAtMs = 1, state = SyncState.HELD, lastError = SYNC_RESULT_UNKNOWN))
            // A create leaves no remote id to reconcile against, so the sync hold blocks the retry.
            assertTrue(dao.hasPlaylistSyncHold("scope-fixture", 42))
            // A held delete on another playlist is a different decision and must not block this one.
            dao.insertOutbox(SyncOutboxRow(accountScope = "scope-fixture", kind = SyncKind.PLAYLIST_DELETE,
                localPlaylistId = 43, remotePlaylistId = "PLremote", createdAtMs = 2,
                state = SyncState.HELD, lastError = SYNC_RESULT_UNKNOWN))
            assertFalse(dao.hasPlaylistSyncHold("scope-fixture", 43))
            assertFalse(dao.hasPlaylistSyncHold("other-scope", 42))
        } finally {
            db.close()
        }
    }

    @Test fun reorderPreservesOccurrenceIdentityAndUpdatesPositions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            val id = dao.createPlaylistWithTracks("Sync", listOf("A", "B", "A", "C"))
            val before = dao.entries(id).first()
            assertEquals(listOf(0, 1, 2, 3), before.map { it.position })
            val reversed = before.reversed()
            dao.reorderEntries(id, reversed)
            val after = dao.entries(id).first()
            assertEquals(before.map { it.id }.reversed(), after.map { it.id })
            assertEquals(listOf(0, 1, 2, 3), after.map { it.position })
            assertEquals(listOf("C", "A", "B", "A"), after.map { it.snapshot })
        } finally {
            db.close()
        }
    }

    @Test fun perAccountSyncPreferencesAreIsolatedAndLegacyHistoryIsFallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "sync-prefs-test-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(name, 0)
        try {
            assertNull(SyncPreferences.autoDecision(prefs, "scope-a"))
            SyncPreferences.setAuto(prefs, "scope-a", true)
            assertTrue(SyncPreferences.autoDecision(prefs, "scope-a") == true)
            assertNull(SyncPreferences.autoDecision(prefs, "scope-b"))
            assertFalse(SyncPreferences.historyEnabled(prefs, "scope-a"))
            prefs.edit().putBoolean("sync_history_enabled", true).commit()
            assertTrue(SyncPreferences.historyEnabled(prefs, "scope-a"))
            SyncPreferences.setHistory(prefs, "scope-a", false)
            assertFalse(SyncPreferences.historyEnabled(prefs, "scope-a"))
            assertTrue(SyncPreferences.historyEnabled(prefs, "scope-b"))
            SyncPreferences.markPreviewSeen(prefs, "scope-a")
            assertTrue(SyncPreferences.previewSeen(prefs, "scope-a"))
            assertFalse(SyncPreferences.previewSeen(prefs, "scope-b"))
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun outboxQueriesAndCancellationAreIsolatedPerAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            dao.insertOutbox(SyncOutboxRow(accountScope = "account-a", kind = SyncKind.LIKE, targetId = "v1", value = "true", createdAtMs = 1_000L))
            dao.insertOutbox(SyncOutboxRow(accountScope = "account-b", kind = SyncKind.LIKE, targetId = "v2", value = "true", createdAtMs = 1_000L))
            assertEquals("v1", dao.nextDue("account-a", 2_000L)?.targetId)
            assertEquals("v2", dao.nextDue("account-b", 2_000L)?.targetId)
            dao.cancelPendingKind("account-a", SyncKind.LIKE)
            assertEquals(0, dao.countPending("account-a"))
            assertEquals(1, dao.countPending("account-b"))
            assertEquals("v2", dao.nextDue("account-b", 2_000L)?.targetId)
        } finally {
            db.close()
        }
    }
}

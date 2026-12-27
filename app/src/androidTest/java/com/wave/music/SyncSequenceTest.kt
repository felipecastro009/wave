package com.wave.music

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sequences, not the rules.
 *
 * Five review rounds found data-loss paths that reading never settled: a decision applied to an
 * account that changed after the question was asked, a page that answers differently twice. Each
 * needs a transport that answers on purpose and a database that behaves like the real one, which is
 * what [SyncApi] exists for.
 */
class SyncSequenceTest {
    private val account = "scope-sequence"

    companion object {
        fun song(video: String) = YtmSong(video, video, emptyList(), null, 0)
    }

    private class MemoryStore : SessionStore {
        private var cookie: String? = null
        private var scope: String? = null
        override fun read(): String? = cookie
        override fun write(cookie: String) { this.cookie = cookie }
        override fun clear() { cookie = null }
        override fun readScope(): String? = scope
        override fun writeScope(scope: String) { this.scope = scope }
        override fun clearScope() { scope = null }
    }

    /** Answers from memory and records the exchange, so a test can assert what the engine did. */
    private class FakeAccount(private val account: String) : SyncApi {
        val entries = mutableMapOf<String, MutableList<ManagedPlaylistEntry>>()
        val titles = mutableMapOf<String, String>()
        val edits = mutableListOf<String>()
        var reads = 0
        var secondReadAnswers: List<ManagedPlaylistEntry>? = null
        var refuseDuplicates = false
        /** The account cannot be reached: an ordinary network failure, not a session change. */
        var failReads = false

        override fun requireActive() = Unit
        override suspend fun rate(videoId: String, liked: Boolean) = Unit
        override suspend fun artist(channelId: String, follow: Boolean) = Unit
        override suspend fun album(id: String, like: Boolean) = Unit
        override suspend fun history(videoId: String, playedSeconds: Long) = Unit

        override suspend fun read(id: String): ManagedPlaylist {
            if (failReads) throw java.io.IOException("sem rede")
            reads++
            val different = secondReadAnswers
            if (reads >= 2 && different != null) return ManagedPlaylist(titles[id], different)
            return ManagedPlaylist(titles[id], entries[id].orEmpty().toList())
        }

        override suspend fun edit(id: String, action: String, video: String, setId: String, before: String): String {
            edits += "$action:$video"
            return when (action) {
                "add" -> {
                    val row = entries.getOrPut(id) { mutableListOf() }
                    // The service refuses a duplicate in the same playlist and answers with an
                    // empty id, which is also what it answers when it added without returning one.
                    if (refuseDuplicates && row.any { it.videoId == video }) return ""
                    val sid = "set-${row.size}"
                    row.add(ManagedPlaylistEntry(video, sid, song(video)))
                    sid
                }
                "remove" -> { entries[id]?.removeAll { it.setVideoId == setId }; "" }
                "rename" -> { titles[id] = video; "" }
                else -> ""
            }
        }

        override suspend fun addVideo(id: String, video: String) = edit(id, "add", video, "", "")
        override suspend fun create(title: String): String {
            val id = "PL-${title}"
            entries.getOrPut(id) { mutableListOf() }
            titles[id] = title
            return id
        }
        override suspend fun delete(id: String) { entries.remove(id) }
    }

    private var scopeJob: kotlinx.coroutines.Job? = null

    /**
     * The controller keeps state flows alive for as long as its scope lives, and they query the
     * database. Left running, they hit a closed pool as soon as the test ends — which read as a
     * failure in whichever test ran next.
     */
    private fun controller(db: LocalLibrary, fake: FakeAccount, signedIn: Boolean = true): SyncController {
        val session = YouTubeMusicSession(MemoryStore(), newScope = { account })
        // Signing in is what makes a grant possible; the flow alone does not, and a fixture that set
        // only the flow would test a state the engine never sees.
        if (signedIn) check(session.signIn("SAPISID=placeholder")) { "fixture session did not sign in" }
        val job = kotlinx.coroutines.SupervisorJob()
        scopeJob = job
        val own = kotlinx.coroutines.CoroutineScope(job + kotlinx.coroutines.Dispatchers.IO)
        return SyncController(
            scope = own,
            dao = db.syncDao(),
            accountScope = MutableStateFlow(account),
            signedIn = MutableStateFlow(signedIn),
            session = session,
            historyEnabled = { false },
            remoteOverride = { fake }
        )
    }

    /**
     * Stops the controller and **waits for it** before the pool closes.
     *
     * `cancel()` alone only marks the job. A collection already inside `observeLinks` carries on for
     * another moment, and closing the database under it threw `attempt to re-open an already-closed
     * object: SQLiteDatabase: :memory:` from a worker thread — which killed the instrumentation
     * process, not just the test, so every class scheduled after this one never ran. A full-suite run
     * was down to luck: measured over three runs of this class, two passed and one aborted.
     *
     * The join is bounded so a wedged child cannot hang the suite instead of crashing it.
     */
    private suspend fun shutdown(db: LocalLibrary) {
        val job = scopeJob
        scopeJob = null
        job?.cancel()
        kotlinx.coroutines.withTimeoutOrNull(10_000) { job?.join() }
        db.close()
    }

    private fun entry(video: String, set: String) = ManagedPlaylistEntry(video, set, song(video))

    private fun snapshot(video: String) = Track(
        id = "$YTM_PREFIX$video",
        title = video,
        record = Record(video, video, "", "", ArtKey.Night),
        seconds = 0,
        artwork = null
    ).librarySnapshot()

    /** A track that lives only on this device: an id the account has never seen. */
    private fun fileSnapshot(name: String) = Track(
        id = "local:$name",
        title = name,
        record = Record(name, name, "", "", ArtKey.Night),
        seconds = 0,
        artwork = null
    ).librarySnapshot()

    private fun linked(db: LocalLibrary, tracks: List<String>): Long = runBlocking {
        val id = db.dao().insertPlaylist(LocalPlaylist(name = "Mix"))
        tracks.forEachIndexed { index, video ->
            db.dao().addEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot(video), position = index))
        }
        db.syncDao().putLink(
            PlaylistSyncRow(
                localPlaylistId = id, accountScope = account, remotePlaylistId = "PL1",
                ownership = PlaylistOwnership.OWNED, baseName = "Mix"
            )
        )
        id
    }

    /** A playlist already synchronized with the account: both baselines match both sides. */
    private fun linkedSynced(db: LocalLibrary, tracks: List<String>): Long = runBlocking {
        val id = db.dao().insertPlaylist(LocalPlaylist(name = "Mix"))
        val snaps = tracks.mapIndexed { index, video ->
            val entryId = db.dao().insertEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot(video), position = index))
            SyncLocalSnapshot(entryId, video, index)
        }
        db.syncDao().putLink(
            PlaylistSyncRow(
                localPlaylistId = id, accountScope = account, remotePlaylistId = "PL1",
                ownership = PlaylistOwnership.OWNED, baseName = "Mix",
                baseLocal = SyncSnapshots.encodeLocalPairs(snaps),
                baseRemote = SyncSnapshots.encodeRemote(
                    tracks.mapIndexed { index, video -> PlaylistMerge.RemoteEntry(video, "s-$index") }
                )
            )
        )
        id
    }

    @Test
    fun aTrackAddedTwiceIsRefusedInsteadOfHoldingThePlaylist() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            fake.refuseDuplicates = true
            val sync = controller(db, fake)
            val id = linkedSynced(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("A", "s-0"))
            fake.titles["PL1"] = "Mix"
            // Same track a second time: a local duplicate the account will never accept.
            db.dao().insertEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot("A"), position = 1))

            sync.syncPlaylist(id)
            sync.drainDue()

            // The refusal is permanent and speaks. Treating it as a write without an answer put the
            // playlist on hold, and the retry sent the same duplicate again — a wedge made out of one
            // track added twice.
            assertEquals(1, fake.entries["PL1"]?.size)
            assertNull("a recusa não é uma escrita sem resposta", db.syncDao().link(id)?.lastError)
            assertEquals(
                "a playlist continua editável",
                PlaylistMutation.RAN,
                sync.mutateLinkedPlaylist(id) { }
            )
        } finally {
            shutdown(db)
        }
    }

    @Test fun anAnswerBoundToAQuestionNobodyAskedAnyMoreIsNotApplied() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"))
            fake.titles["PL1"] = "Mix"
            sync.syncPlaylist(id)
            sync.drainDue()
            val asked = db.syncDao().playlistSyncValue(account, id)!!

            // The person answers the first question.
            sync.resolveConflict(id, PLAYLIST_FORCE_LOCAL, asked)
            sync.drainDue()
            assertEquals(listOf("A"), fake.entries["PL1"]?.map { it.videoId })

            // The account moves again and so does the local copy, so a new question is raised with
            // its own yardstick. The dialog was reopened while the first answer was in flight; the
            // second answer was still carrying the old question's reference.
            fake.entries["PL1"]!!.add(entry("C", "s-c"))
            db.dao().insertEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot("D"), position = 1))
            sync.syncPlaylist(id)
            sync.drainDue()
            assertTrue("uma pergunta nova precisa ter sido levantada", db.syncDao().playlistSyncValue(account, id) != asked)

            sync.resolveConflict(id, PLAYLIST_FORCE_LOCAL, asked)
            sync.drainDue()

            // Measured against the question it answered, the second answer is stale and applies
            // nothing. Measured against the newest reference, it would have deleted C.
            assertTrue(
                "C não pode ter sido apagado por uma resposta velha",
                fake.entries["PL1"]!!.any { it.videoId == "C" }
            )

            // And an answer that arrives with no reference at all — the dialog read the question
            // after the first answer had already consumed it — is not an answer either. Treating
            // null as agreement made the check pass by default in exactly that race.
            sync.resolveConflict(id, PLAYLIST_FORCE_LOCAL, null)
            sync.drainDue()
            assertTrue(
                "uma resposta sem referência também não pode ser aplicada",
                fake.entries["PL1"]!!.any { it.videoId == "C" }
            )
        } finally {
            shutdown(db)
        }
    }

    @Test fun oneLocalFileDoesNotStopTheWholePlaylistFromSyncing() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linkedSynced(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("A", "s-0"))
            fake.titles["PL1"] = "Mix"
            // A file that exists only on this device, sitting in a playlist the engine mirrors.
            db.dao().insertEntry(LocalPlaylistEntry(playlistId = id, snapshot = fileSnapshot("ferias"), position = 1))
            db.dao().insertEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot("B"), position = 2))

            sync.syncPlaylist(id)
            sync.drainDue()

            // The account gets the track it can hold; the file is not sent, not an error, and not
            // deleted. Rejecting the whole playlist for it made every later edit fail as well.
            assertEquals(listOf("A", "B"), fake.entries["PL1"]?.map { it.videoId })
            assertTrue(
                "o arquivo local continua na playlist",
                db.dao().readEntries(id).any { it.snapshot.contains("ferias") }
            )
        } finally {
            shutdown(db)
        }
    }

    @Test fun withoutASessionALinkedPlaylistStillRefusesLocalEdits() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake, signedIn = false)
            val id = linkedSynced(db, listOf("A"))

            // Signed out, the link cannot be checked — but it exists, so this playlist belongs to an
            // account. Answering "not linked" let the model fall through to a plain local insert: the
            // saved copy accepted an addition the detail screen then refused to remove.
            assertEquals(
                PlaylistEntryAddition.READ_ONLY,
                sync.addEntryToLinkedPlaylist(id, snapshot("D"))
            )
            assertEquals(1, db.dao().readEntries(id).size)
        } finally {
            shutdown(db)
        }
    }

    @Test fun aConflictIsRaisedWithTheAccountItSaw() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"))
            fake.titles["PL1"] = "Mix"

            sync.syncPlaylist(id)
            sync.drainDue()

            // Both sides moved, so the engine asks — and the question has to carry the account state
            // it saw, or nothing can check the answer against it later.
            val reference = conflictReference(db.syncDao().playlistSyncValue(account, id))
            assertEquals(listOf("B" to "s-b"), reference?.entries)
            assertEquals("Mix", reference?.title)
            assertEquals(SyncState.CONFLICT, db.syncDao().link(id)?.lastError)
        } finally {
            shutdown(db)
        }
    }

    @Test fun aDecisionAboutAnAccountThatMovedDoesNotRemoveAnything() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.titles["PL1"] = "Mix"
            // The account now holds what the person decided about, and one more: another client
            // added C after the question was asked.
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"), entry("C", "s-c"))
            db.syncDao().insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
                    localPlaylistId = id, createdAtMs = 1,
                    value = encodeChoice(PLAYLIST_FORCE_LOCAL, ChoiceReference("Mix", listOf("B" to "s-b")))
                )
            )

            sync.drainDue()

            // "Use my version" was decided before C existed. Applying it would delete C, so the
            // decision is stale and the engine asks again instead.
            assertEquals(listOf("B", "C"), fake.entries["PL1"]?.map { it.videoId })
            assertTrue("nenhuma remoção pode ter sido enviada", fake.edits.none { it.startsWith("remove") })
            assertEquals(SyncState.CONFLICT, db.syncDao().link(id)?.lastError)
        } finally {
            shutdown(db)
        }
    }

    @Test fun aDecisionAboutAnAccountThatDidNotMoveIsApplied() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.titles["PL1"] = "Mix"
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"))
            db.syncDao().insertOutbox(decision(id, PLAYLIST_FORCE_LOCAL, listOf("B" to "s-b")))

            sync.drainDue()

            // The control for the stale case: same decision, same account it was made about. It has
            // to run, or "nothing happened" would be indistinguishable from "the guard worked".
            assertEquals(listOf("A"), fake.entries["PL1"]?.map { it.videoId })
            assertNull(db.syncDao().link(id)?.lastError)
        } finally {
            shutdown(db)
        }
    }

    @Test fun aPlaylistOfLocalFilesIsNotImportedAfterKeepMine() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            // Only a file from this device, in a playlist linked to an account copy that never held
            // any of our tracks: there is nothing a push could send.
            val id = linked(db, emptyList())
            db.dao().insertEntry(
                LocalPlaylistEntry(playlistId = id, snapshot = fileSnapshot("ferias"), position = 0)
            )
            fake.titles["PL1"] = "Mix"
            fake.entries["PL1"] = mutableListOf(entry("A", "s-a"))
            // Renamed after the link was made: the local name no longer matches the account's, which
            // is the state where recording the local name as the base turns "keep mine" into a pull
            // one pass later.
            db.dao().renamePlaylist(id, "Férias")
            db.syncDao().insertOutbox(decision(id, PLAYLIST_FORCE_LOCAL, listOf("A" to "s-a")))

            sync.drainDue()

            // The answer was "keep my version". Sending it would empty the account copy, so the push
            // is refused — and refusing it is all the restriction may do. The branch used to import
            // the account instead, which is the other side of the same answer: the local copy was
            // replaced by the one the person had just rejected.
            assertTrue("nada pode ter sido enviado", fake.edits.isEmpty())
            assertEquals(listOf("A"), fake.entries["PL1"]?.map { it.videoId })
            val entries = db.dao().readEntries(id)
            assertEquals(1, entries.size)
            assertTrue("o arquivo local continua", entries.single().snapshot.contains("ferias"))

            // And it has to stay refused. The base written here is what the next reconciliation
            // compares against; with the local name in it, the account reads as changed and the pull
            // happens on the following pass — silently, after the answer had been respected once.
            // A new pass needs a row to run: an edit, a retry, or a sync asked for by hand.
            sync.syncPlaylist(id)
            sync.drainDue()
            assertEquals(listOf("A"), fake.entries["PL1"]?.map { it.videoId })
            val after = db.dao().readEntries(id)
            assertEquals("a faixa recusada não pode ser importada depois", 1, after.size)
            assertTrue(after.single().snapshot.contains("ferias"))
            assertEquals("Férias", db.dao().playlists().first().first { it.id == id }.name)
        } finally {
            shutdown(db)
        }
    }

    @Test fun choosingTheAccountImportsIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.titles["PL1"] = "Mix"
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"))
            db.syncDao().insertOutbox(decision(id, PLAYLIST_FORCE_REMOTE, listOf("B" to "s-b")))

            sync.drainDue()

            val entries = db.dao().readEntries(id)
            assertEquals(1, entries.size)
            assertEquals("$YTM_PREFIX" + "B", libraryTrack(entries.single().snapshot).id)
        } finally {
            shutdown(db)
        }
    }

    @Test fun answeringAConflictAboutAnAccountThatMovedAsksAgain() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.titles["PL1"] = "Mix"
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"))

            // The whole cycle through the screen: the conflict is raised by the engine, answered the
            // way a person answers it, and drained. Every other test injects the decision; this one
            // takes the path the app actually takes.
            sync.syncPlaylist(id)
            sync.drainDue()
            assertEquals(SyncState.CONFLICT, db.syncDao().link(id)?.lastError)

            // Another client adds C while the dialog is open, then the answer arrives, bound to the
            // question the dialog showed.
            val asked = db.syncDao().playlistSyncValue(account, id)!!
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"), entry("C", "s-c"))
            sync.resolveConflict(id, PLAYLIST_FORCE_LOCAL, asked)
            sync.drainDue()

            // The answer was about [B], the account holds [B, C]: it does not apply, and the playlist
            // is asking again with the state it now sees.
            assertEquals(listOf("B", "C"), fake.entries["PL1"]?.map { it.videoId })
            assertTrue(fake.edits.none { it.startsWith("remove") })
            assertEquals(SyncState.CONFLICT, db.syncDao().link(id)?.lastError)
            assertEquals(
                listOf("B" to "s-b", "C" to "s-c"),
                conflictReference(db.syncDao().playlistSyncValue(account, id))?.entries
            )
        } finally {
            shutdown(db)
        }
    }

    @Test fun answeringAConflictAboutAnAccountThatDidNotMoveAppliesIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.titles["PL1"] = "Mix"
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"))

            sync.syncPlaylist(id)
            sync.drainDue()
            // The screen answers with the question it showed; without it the engine cannot tell an
            // answer to this question from an answer to one that already went by.
            val asked = db.syncDao().playlistSyncValue(account, id)!!
            sync.resolveConflict(id, PLAYLIST_FORCE_LOCAL, asked)
            sync.drainDue()

            // Same path, account unchanged: the decision runs and the account ends up with A.
            assertEquals(listOf("A"), fake.entries["PL1"]?.map { it.videoId })
            assertNull(db.syncDao().link(id)?.lastError)
        } finally {
            shutdown(db)
        }
    }

    @Test fun keepBothLeavesTheHoldBehindWhenTheAccountCannotBeRead() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            // An interrupted write: the playlist is held, nobody is being asked anything.
            db.syncDao().insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
                    localPlaylistId = id, createdAtMs = 1, state = SyncState.HELD,
                    lastError = SYNC_RESULT_UNKNOWN
                )
            )
            fake.failReads = true

            sync.resolveConflict(id, "both", null)

            // "Keep both" acts on the account, and the account could not be reached. Nothing was
            // created, so releasing the hold would leave the playlist free for an automatic sync to
            // overwrite the very write whose outcome the hold exists to remember.
            assertTrue("o hold continua de pé", db.syncDao().hasSafetyHold(account, id, ""))
        } finally {
            shutdown(db)
        }
    }

    @Test fun keepBothReleasesTheHoldOnceTheCopyExists() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.titles["PL1"] = "Mix"
            fake.entries["PL1"] = mutableListOf(entry("A", "s-0"))
            db.syncDao().insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
                    localPlaylistId = id, createdAtMs = 1, state = SyncState.HELD,
                    lastError = SYNC_RESULT_UNKNOWN
                )
            )

            sync.resolveConflict(id, "both", null)

            // The control: with the account answering, the copy is made and the hold goes with the
            // rows this playlist no longer has. Without this, the test above would pass on an answer
            // that never did anything.
            assertFalse("o hold sai com a cópia feita", db.syncDao().hasSafetyHold(account, id, ""))
            assertEquals(1, db.dao().playlists().first().count { it.name.contains("(YouTube)") })
        } finally {
            shutdown(db)
        }
    }

    @Test fun aConflictLeftWithoutItsMarkIsRecovered() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            db.syncDao().putLink(db.syncDao().link(id)!!.copy(lastError = null))
            // Exactly what a process death between the two writes leaves behind: the question is
            // stored, the link is not marked, and nothing on screen offers to answer it.
            db.syncDao().insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
                    localPlaylistId = id, createdAtMs = 1, state = SyncState.CONFLICT,
                    lastError = SyncState.CONFLICT,
                    value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b")))
                )
            )

            sync.drainDue()

            assertEquals(SyncState.CONFLICT, db.syncDao().link(id)?.lastError)
        } finally {
            shutdown(db)
        }
    }

    private fun decision(id: Long, choice: String, reference: List<Pair<String, String>>) = SyncOutboxRow(
        accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
        localPlaylistId = id, createdAtMs = 1,
        value = encodeChoice(choice, ChoiceReference("Mix", reference))
    )

    @Test fun anUnstableReadReplacesNothing() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val ten = (1..10).map { "L$it" }
            val id = linked(db, ten)
            fake.titles["PL1"] = "Mix"
            // Synchronised bases, so the plan is a pull and the anti-wipe guard is what decides —
            // with empty bases the engine would ask instead of pulling and this test would pass
            // without ever reaching the two-read confirmation.
            val synced = ten.mapIndexed { index, video -> entry(video, "set-$index") }
            db.syncDao().putLink(
                db.syncDao().link(id)!!.copy(
                    baseLocal = SyncSnapshots.encodeLocal(db.dao().readEntries(id)),
                    baseRemote = SyncSnapshots.encodeRemote(synced.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) })
                )
            )
            // The account answers two tracks — small enough to look destructive, so the guard asks
            // for a second read — and then answers four different ones. Neither was agreed on.
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"), entry("C", "s-c"))
            fake.secondReadAnswers = listOf(
                entry("D", "s-d"), entry("E", "s-e"), entry("F", "s-f"), entry("G", "s-g")
            )

            sync.syncPlaylist(id)
            sync.drainDue()

            // Ten local tracks, two reads that disagree, and nothing replaced.
            assertEquals(10, db.dao().readEntries(id).size)
            assertTrue("a confirmação precisa ter acontecido", fake.reads >= 2)
            // The bases still describe the ten tracks: no pull was persisted.
            assertEquals(10, SyncSnapshots.decodeRemote(db.syncDao().link(id)!!.baseRemote).size)
        } finally {
            shutdown(db)
        }
    }

    @Test fun aConflictReferenceSurvivesAReconciliationPass() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.syncDao()
            dao.putLink(
                PlaylistSyncRow(
                    localPlaylistId = 7, accountScope = account, remotePlaylistId = "PL1",
                    ownership = PlaylistOwnership.OWNED
                )
            )
            dao.insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = "7",
                    localPlaylistId = 7, createdAtMs = 1, state = SyncState.CONFLICT, lastError = SyncState.CONFLICT,
                    value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b")))
                )
            )

            // A reconciliation pass runs on its own schedule, while the dialog is still open. Sweeping
            // the reference away left the answer to be measured against a fresh read.
            dao.cancelPlaylistSync(account, 7)
            assertEquals(listOf("B" to "s-b"), conflictReference(dao.playlistSyncValue(account, 7))?.entries)

            // Answering it does spend the reference.
            dao.deleteConflictReference(account, 7)
            assertNull(dao.playlistSyncValue(account, 7))
        } finally {
            shutdown(db)
        }
    }

    /**
     * A saved copy is the app's mirror of someone else's playlist. "Sync is off" made it look local
     * again, so the picker inserted a track the screen then offered no way to remove.
     */
    @Test fun aSavedCopyRefusesLocalEditsWithoutASession() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val sync = controller(db, FakeAccount(account), signedIn = false)
            assertEquals(
                PlaylistMutation.READ_ONLY,
                sync.mutateLinkedPlaylist(savedCopy(db)) { }
            )
        } finally {
            shutdown(db)
        }
    }

    @Test fun aSavedCopyRefusesLocalEditsInAnotherAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val sync = controller(db, FakeAccount(account))
            val id = savedCopy(db, scope = "another-account")
            assertEquals(PlaylistMutation.READ_ONLY, sync.mutateLinkedPlaylist(id) { })
        } finally {
            shutdown(db)
        }
    }

    private fun savedCopy(db: LocalLibrary, scope: String = account): Long = runBlocking {
        val id = db.dao().insertPlaylist(LocalPlaylist(name = "Saved"))
        db.dao().addEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot("A"), position = 0))
        db.syncDao().putLink(
            PlaylistSyncRow(
                localPlaylistId = id, accountScope = scope, remotePlaylistId = "PL1",
                ownership = PlaylistOwnership.SAVED, baseName = "Saved", syncEnabled = false
            )
        )
        id
    }

    /**
     * "Keep both" acts on the account, so it answers a question like the other two do. Accepting a
     * missing reference let it run with nothing open: it released holds that were not there and
     * duplicated a playlist nobody was in conflict about.
     */
    /**
     * A pass that rewrites the base ends the question it started with.
     *
     * The reference used to outlive the pass: the recovery loop found an unmarked question in the
     * queue and put the banner back — on a playlist that was already synchronised, with a dialog
     * that re-opened a conflict between two identical playlists.
     */
    @Test fun aCompletedPassEndsTheQuestionItStartedWith() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linkedSynced(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("A", "s-0"))
            fake.titles["PL1"] = "Mix"
            // A reference left behind by an answer that never landed, with the mark the screen reads.
            db.syncDao().insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
                    localPlaylistId = id, createdAtMs = 1, state = SyncState.CONFLICT,
                    lastError = SyncState.CONFLICT,
                    value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("A" to "s-0")))
                )
            )
            db.syncDao().putLink(db.syncDao().link(id)!!.copy(lastError = SyncState.CONFLICT))
            assertEquals(
                "a pergunta tem de existir antes do passe, ou o teste não prova nada",
                SyncState.CONFLICT, db.syncDao().link(id)?.lastError
            )

            sync.syncPlaylist(id)
            sync.drainDue()

            assertNull("a pergunta não pode sobreviver ao passe", db.syncDao().playlistSyncValue(account, id))
            assertNull("a marca é derivada das linhas", db.syncDao().link(id)?.lastError)
            assertTrue(
                "nada sobra para a recuperação re-marcar",
                db.syncDao().marksToRestate(account).isEmpty()
            )
        } finally {
            shutdown(db)
        }
    }

    /**
     * "Keep both" keeps both.
     *
     * It used to abort in silence: the caller released the hold, which rewrote `lastError` on the
     * link, and `keepBoth` then compared the whole row against the copy it had read a moment earlier.
     * The two never matched, so the duplicate was never made — and the hold was already gone.
     */
    @Test fun keepBothDuplicatesTheAccountCopyWhileTheQuestionIsOpen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linkedSynced(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("A", "s-0"), entry("B", "s-1"))
            fake.titles["PL1"] = "Mix"
            val reference = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("A" to "s-0")))
            db.syncDao().insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
                    localPlaylistId = id, createdAtMs = 1, state = SyncState.CONFLICT,
                    lastError = SyncState.CONFLICT, value = reference
                )
            )
            db.syncDao().putLink(db.syncDao().link(id)!!.copy(lastError = SyncState.CONFLICT))
            val before = db.dao().playlists().first().size

            sync.resolveConflict(id, "both", reference)

            assertEquals(
                "manter ambas tem de criar a cópia",
                before + 1,
                db.dao().playlists().first().size
            )
            assertNull("o vínculo original se desfaz", db.syncDao().link(id))
            assertTrue("a playlist original continua existindo", db.syncDao().playlist(id) != null)
        } finally {
            shutdown(db)
        }
    }

    @Test fun deletingAPlaylistThatHadAQuestionLeavesNoMarkBehind() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("A"))
            fake.titles["PL1"] = "Mix"
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"))
            sync.syncPlaylist(id)
            sync.drainDue()
            assertEquals(SyncState.CONFLICT, db.syncDao().link(id)?.lastError)

            sync.deleteLocalPlaylist(id, deleteRemote = true)

            // The link survives as the ownership proof the remote delete needs. The mark does not:
            // it is derived from the rows, the rows are gone with the playlist, and kept it outlived
            // what it described — the screen counted a conflict over a playlist that no longer
            // existed and opened a dialog with nothing to answer.
            assertNull(db.syncDao().link(id)?.lastError)
            assertFalse(db.syncDao().marksToRestate(account).contains(id))
        } finally {
            shutdown(db)
        }
    }

    @Test fun keepBothDuplicatesTheAccountCopyWhileTheWriteIsHeld() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linkedSynced(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("A", "s-0"), entry("B", "s-1"))
            fake.titles["PL1"] = "Mix"
            // A hold, not a question: nobody is choosing between versions. "Keep both" answers the
            // uncertainty without guessing which side won, and the answer needs no yardstick.
            db.syncDao().insertOutbox(
                SyncOutboxRow(
                    accountScope = account, kind = SyncKind.PLAYLIST_SYNC, targetId = id.toString(),
                    localPlaylistId = id, createdAtMs = 1, state = SyncState.HELD,
                    lastError = SYNC_RESULT_UNKNOWN
                )
            )
            db.syncDao().putLink(db.syncDao().link(id)!!.copy(lastError = SYNC_RESULT_UNKNOWN))
            val before = db.dao().playlists().first().size

            sync.resolveConflict(id, "both", null)

            assertEquals(
                "manter ambas tem de criar a cópia com a escrita retida",
                before + 1,
                db.dao().playlists().first().size
            )
            assertNull("o vínculo original se desfaz", db.syncDao().link(id))
        } finally {
            shutdown(db)
        }
    }

    @Test fun keepBothNeedsAQuestionThatIsStillOpen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linkedSynced(db, listOf("A"))
            fake.entries["PL1"] = mutableListOf(entry("A", "s-0"))
            fake.titles["PL1"] = "Mix"
            val before = db.dao().playlists().first().size

            sync.resolveConflict(id, "both", null)

            assertEquals(
                "sem pergunta aberta, \"manter ambas\" não pode agir",
                before,
                db.dao().playlists().first().size
            )
        } finally {
            shutdown(db)
        }
    }
}

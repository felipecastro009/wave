package com.wave.music

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

        override fun requireActive() = Unit
        override suspend fun rate(videoId: String, liked: Boolean) = Unit
        override suspend fun artist(channelId: String, follow: Boolean) = Unit
        override suspend fun album(id: String, like: Boolean) = Unit
        override suspend fun history(videoId: String) = Unit

        override suspend fun read(id: String): ManagedPlaylist {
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

    private fun controller(db: LocalLibrary, fake: FakeAccount): SyncController {
        val session = YouTubeMusicSession(MemoryStore(), newScope = { account })
        check(session.signIn("SAPISID=placeholder")) { "fixture session did not sign in" }
        return SyncController(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO),
            dao = db.syncDao(),
            accountScope = MutableStateFlow(account),
            signedIn = MutableStateFlow(true),
            session = session,
            historyEnabled = { false },
            remoteOverride = { fake }
        )
    }

    private fun entry(video: String, set: String) = ManagedPlaylistEntry(video, set, song(video))

    private fun snapshot(video: String) = Track(
        id = "$YTM_PREFIX$video",
        title = video,
        record = Record(video, video, "", "", ArtKey.Night),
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
            db.close()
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
            db.close()
        }
    }

    @Test fun anUnstableReadReplacesNothing() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val fake = FakeAccount(account)
            val sync = controller(db, fake)
            val id = linked(db, listOf("L1", "L2", "L3", "L4", "L5", "L6"))
            fake.titles["PL1"] = "Mix"
            // First read is small enough to look destructive; the confirmation read answers
            // something else entirely. Neither answer was agreed on, so nothing may be replaced.
            fake.entries["PL1"] = mutableListOf(entry("B", "s-b"), entry("C", "s-c"))
            fake.secondReadAnswers = listOf(
                entry("D", "s-d"), entry("E", "s-e"), entry("F", "s-f"), entry("G", "s-g")
            )

            sync.syncPlaylist(id)
            sync.drainDue()

            assertEquals(6, db.dao().readEntries(id).size)
        } finally {
            db.close()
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
            db.close()
        }
    }
}

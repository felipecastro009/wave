package com.wave.music

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Execution proof for the listening collector — the one part of Fase 1 that only exists when there is
 * a transport, and the reason eight commits in a row declared it `NOT_RUN`.
 *
 * It plays generated WAV files through the real `MusicModel`, resolver, queue engine and Media3
 * transport, and then reads the row the collector wrote. No network, no account, no listener data:
 * the files are sine tones written into `filesDir/audio` by the test itself, and the database is the
 * isolated one of the `com.wave.music.synctest` package. It runs with `-PwaveSyncTest=true`.
 *
 * What it can prove here: the reason each entry ended, that the milestone no longer closes the entry,
 * that a skip is a rejection while a natural end is not, and that `surface` and `playOrigin` come
 * from the moment the entry opened — not from the queue that replaced it.
 */
class EventCollectorTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext
    private val dao get() = LocalLibrary.get(app, emptySet()).dao()

    /**
     * These tests write rows, so they only run in the isolated QA package
     * (`-PwaveSyncTest=true`, `com.wave.music.synctest`), never against a database somebody is using.
     */
    private val isolated = app.packageName.endsWith(".synctest")

    private fun wav(name: String, seconds: Int): File {
        val dir = File(app.filesDir, "audio").apply { if (!isDirectory) check(mkdirs()) }
        val rate = 48_000
        val frames = rate * seconds
        val pcm = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (index in 0 until frames) {
                val envelope = minOf(index, frames - 1 - index, 320).toDouble() / 320
                putShort((kotlin.math.sin(2 * Math.PI * 330 * index / rate) * 1024 * envelope).toInt().toShort())
            }
        }.array()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(pcm.size)
        }.array()
        return File(dir, name).apply {
            outputStream().use { it.write(header); it.write(pcm) }
        }
    }

    private fun track(name: String, title: String, seconds: Int): Track {
        val file = wav(name, seconds)
        val record = Record("wave-event-record", "Fase 1", "Wave Lab", "", ArtKey.Night)
        return Track(file.name, title, record, seconds, listOf("Wave Lab"))
    }

    /**
     * Names carry the run, because the isolated database outlives the test run: a row written by a
     * previous execution would satisfy the first assertion and prove nothing.
     */
    private val run = System.currentTimeMillis().toString()

    private fun rows(): List<PlayEventRow> = runBlocking { dao.recentPlayEvents(400) }

    private fun PlayEventRow.describe(): String =
        "track=$trackId reason=$endReason surface=$surface origin=$playOrigin strategy=$strategyId " +
            "pos=$queuePosition rank=$sourceRank skip=$skippedEarly ratio=$completionRatio " +
            "session=$sessionId scope=$accountScope played=$playedMs duration=$durationMs"


    private fun row(trackId: String): PlayEventRow? = rows().firstOrNull { it.trackId == trackId }

    private fun until(what: String, timeoutMs: Long = 30_000L, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50L)
        }
        throw AssertionError("tempo esgotado esperando $what")
    }

    /**
     * The first play of a process pays the whole resolver: source chain, cache, network timeouts on
     * the sources this build does not have. Later ones are warm, which is why the deadline is wide.
     */
    private fun waitForProgress(model: MusicModel, fraction: Float, timeoutMs: Long = 120_000L) {
        until("a entrada tocar ${(fraction * 100).toInt()} %", timeoutMs) {
            model.playback.value.playing && model.progress.value >= fraction
        }
    }

    /** Launches the real app entry so the process-scoped runtime, engine and transport exist. */
    private fun withModel(block: (MusicModel) -> Unit) = withModelAndActivity { model, _ -> block(model) }

    /** The same harness, with the activity in hand: a test that kills the UI needs to say when. */
    private fun withModelAndActivity(block: (MusicModel, MainActivity) -> Unit) {
        org.junit.Assume.assumeTrue("só no pacote isolado de QA", isolated)
        var scenario: ActivityScenario<MainActivity>? = null
        var created: MusicModel? = null
        try {
            val activity = ActivityScenario.launch<MainActivity>(
                Intent(app, MainActivity::class.java).putExtra("wave.fixture", "home-empty")
            )
            scenario = activity
            lateinit var model: MusicModel
            lateinit var host: MainActivity
            activity.onActivity { context ->
                host = context
                model = ViewModelProvider(context)[MusicModel::class.java]
                assertTrue("esta prova precisa do transporte real", model.realPlayback)
                model.setPrivateSession(false)
                model.setCrossfadeSeconds(0)
                // The same knobs the local-queue harness uses: the file has to be the source this
                // build resolves, so the test measures the collector and not the resolver's chain.
                model.setOfflineOnlyMode(true)
                model.setNormalizeLoudness(false)
                model.setSkipSilence(false)
            }
            created = model
            block(model, host)
        } finally {
            // The knobs this harness turns are persisted preferences: left behind, the next test in
            // the same run opens Home with offline-only on and finds no play buttons there.
            runCatching { created?.setOfflineOnlyMode(false) }
            // The repeat mode belongs to the queue, and the queue belongs to the process runtime: a
            // test that turns `RepeatMode.One` on leaves the next one replaying the same entry
            // forever, and nothing advances.
            created?.let { model ->
                runCatching {
                    inst.runOnMainSync {
                        while (model.playback.value.repeat != RepeatMode.Off) model.repeat()
                    }
                }
            }
            scenario?.close()
        }
    }

    @Test
    fun anEntryHeardToTheEndIsRecordedAsACompletion() {
        val track = track("wave-event-complete-$run.wav", "Conclusão", seconds = 3)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(track), track)
            }
            until(
                "o evento da entrada concluída; linha=${row(track.id)?.describe()} " +
                    "fase=${model.playback.value.phase} progresso=${model.progress.value} " +
                    "playing=${model.playback.value.playing} " +
                    "problema=${model.playbackResolver.resolutionIssueFor(track.id)}"
            ) {
                row(track.id)?.endReason == PlayEndReason.COMPLETED
            }
        }
        val row = requireNotNull(row(track.id))
        assertEquals(row.describe(), PlayEndReason.COMPLETED, row.endReason)
        assertFalse("uma conclusão não é rejeição", row.skippedEarly)
        assertTrue("conclusão exige ter ouvido", row.completionRatio >= .80f)
        // The provenance read at `begin`: it was opened from the search route…
        assertEquals(row.describe(), PlaySurface.SEARCH, row.surface)
        assertEquals("search", row.playOrigin)
        // …by the listener's own choice, with no rank from any catalog.
        assertEquals(PlayStrategy.MANUAL, row.strategyId)
        assertEquals(-1, row.sourceRank)
        assertEquals(0, row.queuePosition)
        assertEquals(eventRecordingKey(track), row.recordingKey)
        assertTrue("a entrada pertence a uma sessão", row.sessionId.isNotBlank())
        assertEquals("sem conta, o escopo é vazio", "", row.accountScope)
    }

    /**
     * A listen with nobody signed in does not inherit the account that left.
     *
     * The runtime remembers the last scope a session was filed under, because the entries that start
     * with the interface gone have no model to ask. The fallback also caught the case where the model
     * *is* attached and its answer is "no account": after a sign-out, the anonymous entries were
     * stamped with the account that had just left, and the session id kept matching impressions that
     * belonged to somebody else.
     */
    @Test
    fun aSignedOutEntryDoesNotInheritTheAccountThatLeft() {
        val track = track("wave-event-scope-$run.wav", "Sem conta", seconds = 3)
        withModel { model ->
            val runtime = requireNotNull(model.runtime)
            // The state a sign-out leaves behind: the last scope a session was filed under, and no
            // push from the model yet — the next entry has to answer for itself.
            runtime.listeningAccountScope = "acct-que-saiu"
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(track), track)
            }
            until(
                "o desfecho da entrada anônima; linha=${row(track.id)?.describe()}",
                120_000L
            ) { row(track.id)?.endReason != null && row(track.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        val row = requireNotNull(row(track.id))
        assertEquals("a conta que saiu não assina a entrada anônima", "", row.accountScope)
    }

    /**
     * Signing in hands the runtime the account it just gained.
     *
     * The session fires `onScopeChanged` after revoking the old grant and before publishing the new
     * one, so a push from there always pushed "nobody": after signing in, an entry that started with
     * the interface gone was filed as anonymous under an account that was connected. The push follows
     * the published scope instead, which is the flow the session sets last.
     */
    @Test
    fun signingInHandsTheRuntimeTheAccountItGained() {
        withModel { model ->
            val runtime = requireNotNull(model.runtime)
            val session = requireNotNull(model.ytmSession) { "este build não tem sessão do YouTube Music" }
            try {
                var signedIn = false
                inst.runOnMainSync { signedIn = session.signIn("SAPISID=wave-scope-fixture") }
                assertTrue("a sessão de teste entrou", signedIn)
                val scope = requireNotNull(session.syncAuthorization()).accountScope
                assertTrue("a conta tem escopo", scope.isNotBlank())
                until("o escopo publicado chegar ao runtime", 10_000L) {
                    runtime.listeningAccountScope == scope
                }
            } finally {
                inst.runOnMainSync { session.signOut() }
            }
            until("a saída de conta esvaziar o lembrado", 10_000L) {
                runtime.listeningAccountScope.isEmpty()
            }
        }
    }

    @Test
    fun theRememberedScopeDoesNotDieWithTheInterfaceThatUsedToCarryIt() {
        withModel { model ->
            val runtime = requireNotNull(model.runtime)
            val session = requireNotNull(model.ytmSession) { "este build não tem sessão do YouTube Music" }
            // The Activity is gone: its scope is cancelled, and with it every collector the model
            // launched. The runtime is process-scoped, and the entry that starts with no interface is
            // exactly the one the remembered account answers for — so the runtime has to follow the
            // session by itself instead of being told by a scope that dies with the screen.
            inst.runOnMainSync { model.viewModelScope.cancel() }
            try {
                var signedIn = false
                inst.runOnMainSync { signedIn = session.signIn("SAPISID=wave-scope-fixture") }
                assertTrue("a sessão de teste entrou", signedIn)
                val scope = requireNotNull(session.syncAuthorization()).accountScope
                assertTrue("a conta tem escopo", scope.isNotBlank())
                until("o escopo chegar ao runtime sem a interface", 10_000L) {
                    runtime.listeningAccountScope == scope
                }
            } finally {
                inst.runOnMainSync { session.signOut() }
            }
        }
    }

    @Test
    fun anEntrySkippedEarlyIsRecordedAsASkipAndCountsAsARejection() {
        val first = track("wave-event-skipped-$run.wav", "Pulada", seconds = 8)
        val second = track("wave-event-next-$run.wav", "Seguinte", seconds = 8)
        var rejected: Set<String> = emptySet()
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(first, second), first)
            }
            waitForProgress(model, .20f)
            inst.runOnMainSync { model.next() }
            until("o evento da entrada pulada") { row(first.id) != null }
            // The rejection set the autoplay reads is written by the same publish, on the main thread.
            until(
                "o conjunto de rejeitados; linha=${row(first.id)?.describe()} " +
                    "conjunto=${model.sessionEarlySkippedIds.value}"
            ) { first.id in model.sessionEarlySkippedIds.value }
            rejected = model.sessionEarlySkippedIds.value
        }
        val row = requireNotNull(row(first.id))
        // The stamp the caller left before the entry changed, not a guess from the completion ratio:
        // an advance at 99 % and a natural end look identical from the numbers alone.
        assertEquals(row.describe(), PlayEndReason.USER_SKIP, row.endReason)
        assertTrue("pular cedo é rejeição", row.skippedEarly)
        assertTrue("o pulo precoce alimenta o conjunto que o autoplay consulta", first.id in rejected)
    }

    /**
     * A reason stamped for an entry that had already closed belongs to nobody.
     *
     * Playing the same track again while the tracker still holds the id of the entry that just ended
     * is the path: the install stamps `QUEUE_REPLACED`, the close of that old entry never runs
     * because it was already closed, and the stamp was left for the entry that came next — which was
     * then recorded as replaced even though it played to the end.
     */
    @Test
    fun aQueueInstalledOverAClosedEntryDoesNotStampTheNextOne() {
        val replay = track("wave-event-replay-$run.wav", "Repetida", seconds = 3)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(replay), replay)
            }
            until("a primeira linha; linha=${row(replay.id)?.describe()}") {
                row(replay.id)?.endReason == PlayEndReason.COMPLETED
            }
            // Playback is over and the tracker still holds the id of the entry that closed.
            inst.runOnMainSync { model.play(listOf(replay), replay) }
            until("a segunda linha", 120_000L) { rows().count { it.trackId == replay.id } == 2 }
            // The milestone writes the second row early, with `UNKNOWN`; the close is what stamps it.
            until("a segunda entrada fechar") { row(replay.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        // `row` reads the newest: the second play, which ended the same way as the first.
        val latest = requireNotNull(row(replay.id))
        assertEquals(latest.describe(), PlayEndReason.COMPLETED, latest.endReason)
    }

    /**
     * The listen after a retry is its own listening occurrence.
     *
     * A source that failed closes the entry, and the retry keeps the queue generation and the entry
     * id — the tracker's key does not change. Without reopening the entry, the listen that followed
     * the retry was never recorded: the only row left was the failure, which writes nothing.
     */
    @Test
    fun theListenAfterARetryIsRecordedAsItsOwnEntry() {
        val name = "wave-event-retry-$run.wav"
        // Built by hand: the file it names does not exist yet, and that is the failure.
        val retried = Track(
            name, "Retentativa", Record("wave-event-record", "Fase 1", "Wave Lab", "", ArtKey.Night),
            seconds = 3, artists = listOf("Wave Lab")
        )
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(retried), retried)
            }
            until("a fonte falhar; problema=${model.playbackResolver.resolutionIssueFor(retried.id)}", 120_000L) {
                model.playback.value.phase == PlaybackPhase.Failed
            }
            // The audio the resolver could not find now exists; asking again is the retry.
            wav(name, 3)
            inst.runOnMainSync { model.toggle() }
            until("a entrada da retentativa fechar; linha=${row(retried.id)?.describe()}") {
                row(retried.id)?.endReason == PlayEndReason.COMPLETED
            }
        }
        val row = requireNotNull(row(retried.id))
        assertEquals(row.describe(), PlayEndReason.COMPLETED, row.endReason)
        assertTrue("a retentativa foi ouvida", row.completionRatio >= .80f)
    }

    /**
     * Selecting an entry of the queue already installed keeps the queue's producer.
     *
     * The podcast opens no entry, so the collector is parked when `playQueued` publishes: it reads the
     * new generation *inside* the call, before the model can say the queue stayed the same.
     * Unannounced, that read adopted the generation as a queue nobody declared and cleared every
     * entry's origin — the entry the listener just tapped came out as `unknown`, and so would every
     * entry after it.
     */
    @Test
    fun anEntrySelectedInTheSameQueueKeepsTheProducerOfTheQueue() {
        val podcastFile = wav("wave-event-tap-podcast-$run.wav", 6)
        val podcast = Track(
            podcastFile.name, "Episódio de teste",
            Record("wave-event-record", "Fase 1", "Wave Lab", "", ArtKey.Night),
            seconds = 6, artists = listOf("Wave Lab"), isPodcast = true
        )
        val next = track("wave-event-tap-next-$run.wav", "Tocada", seconds = 3)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(
                    PlayingFrom("Busca de teste", route = "search"),
                    listOf(podcast, next), podcast
                )
            }
            waitForProgress(model, .20f)
            val id = model.playback.value.entryIds[1]
            // The listener taps the second entry of the queue that is already installed.
            inst.runOnMainSync { model.playQueued(id) }
            until(
                "o desfecho da entrada tocada; linha=${row(next.id)?.describe()}",
                180_000L
            ) { row(next.id)?.endReason != null && row(next.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        val row = requireNotNull(row(next.id))
        assertEquals(
            "a fila instalada continua sendo a produtora",
            PlayStrategy.MANUAL,
            row.strategyId
        )
    }

    /**
     * A selection that installed nothing keeps the source the queue was opened from.
     *
     * `installSelection` declared the new source before installing, and a selection with nothing
     * playable installed nothing — but the declaration stayed. The entry that came next read its
     * surface from a selection that never happened and was filed under `unknown`.
     */
    @Test
    fun aSelectionThatInstalledNothingKeepsTheSourceOfTheQueueThatIsPlaying() {
        val first = track("wave-event-noop-select-$run.wav", "Tocando", seconds = 8)
        val second = track("wave-event-noop-select-next-$run.wav", "Seguinte", seconds = 6)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(first, second), first)
            }
            waitForProgress(model, .20f)
            // Nothing playable: the queue keeps the track and the source it was opened from.
            inst.runOnMainSync { model.play(emptyList(), null) }
            inst.runOnMainSync { model.next() }
            until(
                "o desfecho da entrada que seguiu; linha=${row(second.id)?.describe()}",
                120_000L
            ) { row(second.id)?.endReason != null && row(second.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        val row = requireNotNull(row(second.id))
        assertEquals(row.describe(), PlaySurface.SEARCH, row.surface)
    }

    /**
     * The open row is the one the milestone wrote, and only while it has no reason.
     *
     * `openRowId()` is what the report uses to keep a line out of the numbers of reasons. It named
     * rows that already had one — the close that writes a row went through the same assignment as the
     * milestone — and the podcast at the end of the queue is what makes that reachable: the collector
     * closes the music entry and opens nothing, so nothing came along to clear the stale id.
     */
    @Test
    fun theOpenRowIsTheOneTheMilestoneWroteAndOnlyWhileItHasNoReason() {
        val first = track("wave-event-open-row-$run.wav", "Aberta", seconds = 6)
        val second = track("wave-event-open-row-next-$run.wav", "Depois", seconds = 6)
        val podcastFile = wav("wave-event-open-row-podcast-$run.wav", 8)
        val podcast = Track(
            podcastFile.name, "Episódio de teste",
            Record("wave-event-record", "Fase 1", "Wave Lab", "", ArtKey.Night),
            seconds = 8, artists = listOf("Wave Lab"), isPodcast = true
        )
        withModel { model ->
            val recorder = requireNotNull(model.runtime).recorder
            // A entrada que segue: a linha nasce no marco e é ela que está aberta.
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(first, podcast), first)
            }
            waitForProgress(model, .20f)
            assertNull("antes do marco não há linha aberta", recorder.openRowId())
            until("o marco da primeira entrada; linha=${row(first.id)?.describe()}", 120_000L) {
                row(first.id)?.endReason == PlayEndReason.UNKNOWN
            }
            assertEquals("a linha aberta é a do marco", row(first.id)?.id, recorder.openRowId())

            // A segunda faixa pulada antes do marco: o fechamento escreve a linha com o motivo, e o
            // episódio que vem depois não abre entrada nenhuma.
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(second, podcast), second)
            }
            waitForProgress(model, .20f)
            inst.runOnMainSync { model.next() }
            until("a linha do pulo; linha=${row(second.id)?.describe()}") {
                row(second.id)?.endReason == PlayEndReason.USER_SKIP
            }
            // The close's own write happens after the row is visible in the database.
            android.os.SystemClock.sleep(500L)
            inst.waitForIdleSync()
            assertNull("a linha do pulo já tem motivo", recorder.openRowId())
        }
    }

    /**
     * A skip from the notification is the same skip as the one from the button.
     *
     * The service bridge used to call the engine directly, so the entry closed without the stamp:
     * what the listener did was recorded as `UNKNOWN` instead of a skip. This drives the bridge the
     * way the notification does — it is the same callback the service invokes.
     */
    @Test
    fun aSkipFromOutsideTheAppIsRecordedAsASkip() {
        val first = track("wave-event-bgskip-$run.wav", "Pulada de fora", seconds = 8)
        val second = track("wave-event-after-bgskip-$run.wav", "Depois", seconds = 8)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(first, second), first)
            }
            waitForProgress(model, .20f)
            inst.runOnMainSync { PlaybackServiceBridge.onSkipNext?.invoke() }
            until("o evento da entrada pulada pela notificação; linha=${row(first.id)?.describe()}") {
                row(first.id) != null
            }
        }
        val row = requireNotNull(row(first.id))
        assertEquals(row.describe(), PlayEndReason.USER_SKIP, row.endReason)
        assertTrue("o pulo de fora é rejeição como o de dentro", row.skippedEarly)
    }

    /**
     * `Anterior` from outside, past the third second, restarts the track — it does not end it.
     *
     * The notification's `previous` goes through the same queue rule as the button: before three
     * seconds it moves back, after it rewinds. The rewind keeps the entry, and the stamp the bridge
     * wrote for "the listener skipped" stayed behind, so a track that was then heard to its end was
     * recorded as a skip. The model's own `previous()` already dropped it; the door without a model
     * did not — which is the door the notification uses when the interface is gone.
     */
    @Test
    fun aPreviousFromOutsideThatOnlyRewindsDoesNotStampTheTrack() {
        // Ten seconds, not six: this one waits for the third second (60 % of six is 3.6 s), and the
        // destroy plus the idle sync that follow need to fit in what is left of the audio, or the
        // track ends naturally and answers the test with the end it was looking for.
        val track = track("wave-event-bgprev-$run.wav", "Anterior de fora", seconds = 10)
        withModelAndActivity { model, activity ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(track), track)
            }
            until("a faixa passar do terceiro segundo") { model.progress.value >= .60f }
            // No model attached: this is the bridge's own path, the one the notification takes with
            // the interface gone.
            inst.runOnMainSync { activity.finish() }
            // The same wait as the `next` test below: `finish()` is a request, and invoking the
            // bridge before the destruction runs would reach the model's own `previous()` instead
            // of the door this test is about.
            until("a atividade ser destruída") { activity.isDestroyed }
            inst.waitForIdleSync()
            inst.runOnMainSync { PlaybackServiceBridge.onSkipPrevious?.invoke() }
            until(
                "o desfecho da entrada reiniciada; linha=${row(track.id)?.describe()}",
                180_000L
            ) { row(track.id)?.endReason != null && row(track.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        val row = requireNotNull(row(track.id))
        assertEquals(row.describe(), PlayEndReason.COMPLETED, row.endReason)
        assertFalse("o listener não pulou a faixa", row.skippedEarly)
    }

    /**
     * `Próxima` at the end of a one-item queue restarts the track — it does not end it.
     *
     * `advance` keeps the index and the entry, so the entry the listener asked to leave is the one
     * that came back and plays to its end. The stamp the bridge wrote for "the listener skipped"
     * stayed behind and closed that natural end as `USER_SKIP`. The model's own `next()` already
     * dropped it; the door without a model — the one the notification uses — did not.
     */
    @Test
    fun aNextFromOutsideThatOnlyRestartsTheQueueDoesNotStampTheTrack() {
        // Six seconds, not three: the destruction and the idle sync can take a while on an emulator
        // under load, and a track that ends before the bridge is invoked answers the test with the
        // natural end it was looking for.
        val track = track("wave-event-bgnext-$run.wav", "Próxima de fora", seconds = 6)
        withModelAndActivity { model, activity ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(track), track)
            }
            waitForProgress(model, .20f)
            // No model attached: this is the bridge's own path. `finish()` is a request — the
            // destruction, and with it the moment the bridge stops having a model, arrives after it.
            inst.runOnMainSync { activity.finish() }
            until("a atividade ser destruída") { activity.isDestroyed }
            inst.waitForIdleSync()
            inst.runOnMainSync { PlaybackServiceBridge.onSkipNext?.invoke() }
            until(
                "o desfecho da entrada reiniciada pela notificação; linha=${row(track.id)?.describe()}",
                180_000L
            ) { row(track.id)?.endReason != null && row(track.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        val row = requireNotNull(row(track.id))
        assertEquals(row.describe(), PlayEndReason.COMPLETED, row.endReason)
        assertFalse("o listener não pulou a faixa", row.skippedEarly)
    }

    /**
     * A queue command that selected nothing is not a reason for the track that kept playing.
     *
     * `playQueued` stamps `QUEUE_REPLACED` before asking the engine, which is right when the engine
     * moves: an entry left behind did leave. When the id is no longer in the queue the engine returns
     * without touching anything — and the stamp stayed, labelling the natural end of a track nobody
     * replaced.
     */
    @Test
    fun aQueueCommandThatSelectedNothingDoesNotRelabelTheEndingTrack() {
        val track = track("wave-event-noop-$run.wav", "Sem toque", seconds = 3)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(track), track)
            }
            waitForProgress(model, .20f)
            // The entry the command names is not in the queue any more: nothing is selected.
            inst.runOnMainSync { model.playQueued("play:nao-existe") }
            until(
                "o desfecho da entrada que ninguém substituiu; linha=${row(track.id)?.describe()}",
                120_000L
            ) { row(track.id)?.endReason != null && row(track.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        val row = requireNotNull(row(track.id))
        assertEquals(row.describe(), PlayEndReason.COMPLETED, row.endReason)
    }

    /**
     * The listen that continues after the UI is gone is still recorded.
     *
     * Playback belongs to the process-scoped runtime, so finishing the activity does not stop the
     * audio — and it must not stop the collector either. Owned by the ViewModel, it died with the
     * activity: the open entry never closed and nothing that played afterwards reached the table.
     * This finishes the activity mid-track and asks for the row of an entry that ended with no model.
     */
    @Test
    fun theListeningOutlivesTheModelThatStartedIt() {
        val track = track("wave-event-after-ui-$run.wav", "Depois da UI", seconds = 3)
        withModelAndActivity { model, activity ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(track), track)
            }
            waitForProgress(model, .20f)
            // Nothing is written before the milestone, so a row that appears after the finish can
            // only have been written by a collector that outlived the model.
            assertNull("a entrada ainda não escreveu nada", row(track.id))
            // The UI goes away and the audio stays.
            inst.runOnMainSync { activity.finish() }
            until("a linha da entrada que seguiu tocando; linha=${row(track.id)?.describe()}", 120_000L) {
                row(track.id)?.endReason == PlayEndReason.COMPLETED
            }
        }
        val row = requireNotNull(row(track.id))
        assertEquals(row.describe(), PlayEndReason.COMPLETED, row.endReason)
        assertTrue("a entrada que seguiu tocando foi ouvida", row.completionRatio >= .80f)
    }

    /**
     * An entry that starts with no interface attached still knows who produced it.
     *
     * The producer list lived in the model, and playback does not. Every entry that began after the
     * activity was gone read its origin from a map that had died with the UI and came out as
     * `strategyId = unknown` with `sourceRank = -1` — which the contract defines as "the catalog did
     * not offer this track", the exact opposite of a catalog entry. It also dropped the entry out of
     * the offered/started pairing the report is built on.
     */
    @Test
    fun anEntryThatStartsWithNoInterfaceKeepsItsProvenance() {
        val first = track("wave-event-detached-first-$run.wav", "Primeira", seconds = 3)
        val second = track("wave-event-detached-second-$run.wav", "Segunda", seconds = 6)
        var appended = ""
        withModelAndActivity { model, activity ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(first, second), first)
            }
            appended = model.playback.value.entryIds[1]
            // The autoplay appended this entry with the rank the catalog offered it at; the model
            // records it where the queue's producer list lives.
            inst.runOnMainSync { model.onAutoplayAppended(appended, 3) }
            assertEquals(
                "o modelo grava na lista que o runtime guarda",
                EntryOrigin(PlayStrategy.AUTOPLAY, 3),
                model.entryOriginOf(appended)
            )
            waitForProgress(model, .20f)
            inst.runOnMainSync { activity.finish() }
            until("a linha da entrada que começou sem interface; linha=${row(second.id)?.describe()}", 120_000L) {
                row(second.id)?.endReason != null && row(second.id)?.endReason != PlayEndReason.UNKNOWN
            }
        }
        val row = requireNotNull(row(second.id))
        assertEquals(row.describe(), PlayStrategy.AUTOPLAY, row.strategyId)
        assertEquals("o rank do catálogo sobrevive à interface", 3, row.sourceRank)
        assertTrue("a entrada pertence a uma sessão", row.sessionId.isNotBlank())
    }

    /**
     * The autoplay append is recorded by the runtime, because the runtime is the one that appends.
     *
     * It keeps the queue filled with the interface gone, and an interface that is not there has no
     * model to hand the append to. With the record living in the model's hook, the entry appended in
     * the background reached the event as `strategyId = unknown` with `sourceRank = -1` — the
     * catalogue's advice filed as a choice nobody made, and the offer out of the pairing the report
     * divides by. This is the append the network would have produced, through the same function the
     * autoplay calls.
     */
    @Test
    fun anAppendTheAutoplayMakesWithNoInterfaceIsRecordedByTheRuntime() {
        val playing = track("wave-event-append-first-$run.wav", "Tocando", seconds = 8)
        val added = track("wave-event-append-added-$run.wav", "Anexada", seconds = 3)
        withModelAndActivity { model, activity ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(playing), playing)
            }
            waitForProgress(model, .20f)
            inst.runOnMainSync { activity.finish() }
            var appended: String? = null
            inst.runOnMainSync { appended = model.enqueue(added) }
            val id = requireNotNull(appended) { "a entrada não foi anexada" }
            // The same pair the autoplay performs: the append, then the rank the seed offered it at.
            inst.runOnMainSync { requireNotNull(model.runtime).onAutoplayAppended(id, 4) }
            assertEquals(
                "o runtime grava a procedência do que ele mesmo anexou",
                EntryOrigin(PlayStrategy.AUTOPLAY, 4),
                model.entryOriginOf(id)
            )
            inst.runOnMainSync { model.playQueued(id) }
            until(
                "a linha da entrada anexada; linha=${row(added.id)?.describe()}",
                180_000L
            ) { row(added.id)?.endReason != null && row(added.id)?.endReason != PlayEndReason.UNKNOWN }
        }
        val row = requireNotNull(row(added.id))
        assertEquals(row.describe(), PlayStrategy.AUTOPLAY, row.strategyId)
        assertEquals("o rank do catálogo chega à linha", 4, row.sourceRank)
    }

    @Test
    fun anEntryReplacedByANewSelectionKeepsTheSurfaceItOpenedWith() {
        val interrupted = track("wave-event-replaced-$run.wav", "Interrompida", seconds = 8)
        val other = track("wave-event-other-$run.wav", "Outra", seconds = 8)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(interrupted), interrupted)
            }
            waitForProgress(model, .15f)
            // The new selection clears the declared source and installs another queue. The entry that
            // was open has to keep the context it opened with, which is why the collector captured it
            // at `begin` instead of reading the route at the close.
            inst.runOnMainSync { model.play(listOf(other), other) }
            until("o evento da entrada substituída") { row(interrupted.id) != null }
        }
        val row = requireNotNull(row(interrupted.id))
        assertEquals(row.describe(), PlayEndReason.QUEUE_REPLACED, row.endReason)
        // Invariant 1 at the collector: it left early, but it is not a rejection — the listener chose
        // another queue, not another track.
        assertFalse("trocar de fila não é rejeição", row.skippedEarly)
        assertEquals(row.describe(), PlaySurface.SEARCH, row.surface)
        assertEquals("search", row.playOrigin)
        assertEquals(PlayStrategy.MANUAL, row.strategyId)
    }

    /**
     * A track on repeat is as many occurrences as the listener heard.
     *
     * The repeat restarts the audio without moving the queue, so generation, entry id and index all
     * stayed the same and the collector saw one long entry: three passes became one row whose
     * `playedMs` was three plays long.
     */
    @Test
    fun eachPassOfARepeatedTrackIsItsOwnOccurrence() {
        val looped = track("wave-event-repeat-$run.wav", "Em repetição", seconds = 3)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(looped), looped)
            }
            inst.runOnMainSync {
                model.repeat()
                model.repeat()
            }
            assertEquals(RepeatMode.One, model.playback.value.repeat)
            until("a segunda volta começar; linha=${rows().filter { it.trackId == looped.id }.map { it.describe() }}", 180_000L) {
                model.playback.value.entryPass >= 1
            }
            until("as duas linhas da mesma faixa", 180_000L) {
                rows().count { it.trackId == looped.id } >= 2
            }
            until("a primeira volta fechar", 180_000L) {
                rows().count { it.trackId == looped.id && it.endReason != PlayEndReason.UNKNOWN } >= 1
            }
        }
        val passes = rows().filter { it.trackId == looped.id }.sortedBy { it.startedAtMs }
        assertTrue("uma linha por volta: ${passes.map { it.describe() }}", passes.size >= 2)
        assertEquals(passes.first().describe(), PlayEndReason.COMPLETED, passes.first().endReason)
        assertTrue("a volta foi ouvida até o fim", passes.first().completionRatio >= .80f)
    }

    /**
     * A row belongs to the occurrence that wrote it, even when the next occurrence has the same key.
     *
     * The key is the queue generation, the entry and the pass, and all of them repeat when the
     * listener comes back to the entry that just closed. A podcast between the two occurrences is
     * what makes this reachable: the collector closes the music entry and opens nothing for the
     * podcast, so the row of the first occurrence is still the one the collector holds when the same
     * music entry starts again. That second occurrence reached the milestone writing nothing — it
     * was private — and its close stamped the first row with its own reason: a skip of the first
     * seconds came out as a completion with `skippedEarly = 1`.
     */
    @Test
    fun aReopenedEntryDoesNotRewriteTheRowOfItsFirstOccurrence() {
        val first = track("wave-event-reopen-$run.wav", "Reaberta", seconds = 6)
        val podcastFile = wav("wave-event-reopen-podcast-$run.wav", 6)
        val podcast = Track(
            podcastFile.name, "Episódio de teste",
            Record("wave-event-record", "Fase 1", "Wave Lab", "", ArtKey.Night),
            seconds = 6, artists = listOf("Wave Lab"), isPodcast = true
        )
        val third = track("wave-event-reopen-third-$run.wav", "Depois do episódio", seconds = 6)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(
                    PlayingFrom("Busca de teste", route = "search"),
                    listOf(first, podcast, third), first
                )
            }
            waitForProgress(model, .20f)
            // The skip writes its row at its own close: that is the first occurrence of the key.
            inst.runOnMainSync { model.next() }
            until("a linha da entrada pulada; linha=${row(first.id)?.describe()}") { row(first.id) != null }
            // The podcast opens no entry, so the row of the first occurrence is still the open one.
            inst.runOnMainSync { model.setPrivateSession(true) }
            inst.runOnMainSync { model.previous() }
            until("a faixa voltar a tocar; linha=${row(first.id)?.describe()}") {
                model.playback.value.track.id == first.id
            }
            // The second occurrence takes its milestone with nothing to write. That is the fact the
            // row id used to survive: a close with a milestone and no row of its own.
            until("a ocorrência privada passar do marco; linha=${row(first.id)?.describe()}", 120_000L) {
                model.playback.value.track.id == first.id && model.progress.value >= .90f
            }
            inst.runOnMainSync { model.setPrivateSession(false) }
            // A row written after this one can only exist once the close above has been processed.
            until("a linha da faixa que veio depois; linha=${row(first.id)?.describe()}", 180_000L) {
                row(third.id) != null
            }
        }
        val row = requireNotNull(row(first.id))
        assertEquals(row.describe(), PlayEndReason.USER_SKIP, row.endReason)
        assertTrue("um pulo continua sendo um pulo", row.skippedEarly)
        assertEquals("a segunda ocorrência não escreveu linha", 1, rows().count { it.trackId == first.id })
    }

    /**
     * A private entry writes nothing — and it must not edit the row that came before it either.
     *
     * The row id used to be kept on its own. The skip published at its close and left that id open;
     * the next entry took the milestone without writing anything, because it was private, and its
     * close stamped the skipped row with the reason that ended the private one: a skip recorded as a
     * completion, keeping `skippedEarly = 1`. Bound to the entry that wrote it, a row can only receive
     * the reason of its own entry.
     */
    @Test
    fun aPrivateEntryThatReachesTheMilestoneLeavesTheRowBeforeItAlone() {
        val skipped = track("wave-event-before-$run.wav", "Antes da privada", seconds = 8)
        val hidden = track("wave-event-private-$run.wav", "Privada", seconds = 3)
        val after = track("wave-event-after-$run.wav", "Depois da privada", seconds = 8)
        withModel { model ->
            inst.runOnMainSync {
                model.playFrom(PlayingFrom("Busca de teste", route = "search"), listOf(skipped, hidden, after), skipped)
            }
            waitForProgress(model, .20f)
            // The skip writes its row at its close, and is what leaves a row id open.
            inst.runOnMainSync { model.next() }
            until("a linha da entrada pulada") { row(skipped.id) != null }
            // From here on the entry writes nothing, not even when it reaches the milestone.
            inst.runOnMainSync { model.setPrivateSession(true) }
            until("a entrada privada terminar e a seguinte começar; linha=${row(skipped.id)?.describe()}") {
                model.playback.value.track.id == after.id
            }
        }
        val row = requireNotNull(row(skipped.id))
        assertEquals(row.describe(), PlayEndReason.USER_SKIP, row.endReason)
        assertTrue("um pulo continua sendo um pulo", row.skippedEarly)
        assertNull("uma entrada privada não escreve linha", row(hidden.id))
    }
}

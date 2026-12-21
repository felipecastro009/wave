package com.wave.music

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Isolated Android harness for focus and session commands; deliberately no Bluetooth or route changes. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LocalMediaSessionGateTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private data class LocalSession(
        val app: Context,
        val model: MusicModel,
        val player: ExoPlayer,
        val controller: MediaController,
        val first: Track,
        val episode: Track
    )

    @Test fun controllerMetadataAndPodcastCommandsKeepPausedOwnership() = withWave { w ->
        main {
            assertEquals(w.first.title, w.controller.mediaMetadata.title?.toString())
            assertEquals(w.first.record.artist, w.controller.mediaMetadata.artist?.toString())
            assertEquals(w.first.record.name, w.controller.mediaMetadata.albumTitle?.toString())
            assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, w.player.audioAttributes.contentType)
            w.controller.pause()
        }
        until("controller pause") { w.model.playback.value.phase == PlaybackPhase.Paused && !w.player.playWhenReady }
        main { w.controller.seekToNextMediaItem() }
        until("paused next and podcast metadata") {
            w.model.playback.value.track.id == w.episode.id && w.player.playbackState == Player.STATE_READY &&
                w.controller.mediaMetadata.title?.toString() == w.episode.title
        }
        main {
            assertEquals(PlaybackPhase.Paused, w.model.playback.value.phase)
            assertFalse(w.player.isPlaying)
            assertEquals(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE, w.controller.mediaMetadata.mediaType)
            assertEquals(w.episode.record.artist, w.controller.mediaMetadata.artist?.toString())
            assertEquals(w.episode.record.name, w.controller.mediaMetadata.albumTitle?.toString())
            assertEquals(C.AUDIO_CONTENT_TYPE_SPEECH, w.player.audioAttributes.contentType)
            w.model.seek(.5f)
        }
        until("exact midpoint before commands") { w.player.currentPosition in 32_400L..32_600L }
        command(w, "BACK_15")
        until("podcast -15 seconds") { w.player.currentPosition in 17_400L..17_600L }
        command(w, "FORWARD_30")
        until("podcast +30 seconds") { w.player.currentPosition in 47_400L..47_600L }
        main {
            assertEquals(w.episode.id, w.model.playback.value.track.id)
            assertEquals(PlaybackPhase.Paused, w.model.playback.value.phase)
            assertFalse(w.player.isPlaying)
        }
        evidence("controller; musicToSpeech=true; metadata=title/artist/album/type; nextPaused=true; podcastMs=32500/17500/47500")
    }

    @Test fun syntheticAndroidMediaKeysReachTheAlreadyActiveWaveSession() = withWave { w ->
        val manager = w.app.getSystemService(AudioManager::class.java)
        fun dispatch(key: Int) = main {
            val now = SystemClock.uptimeMillis()
            manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0))
            manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, key, 0))
        }
        // Input is a synthetic Android media event, never a paired or attached accessory.
        dispatch(KeyEvent.KEYCODE_MEDIA_PAUSE)
        until("media-key pause") { w.model.playback.value.phase == PlaybackPhase.Paused && !w.player.isPlaying }
        dispatch(KeyEvent.KEYCODE_MEDIA_PLAY)
        until("media-key play") { w.model.playback.value.phase == PlaybackPhase.Playing && w.player.isPlaying }
        dispatch(KeyEvent.KEYCODE_MEDIA_NEXT)
        until("media-key next") {
            w.model.playback.value.track.id == w.episode.id &&
                w.controller.mediaMetadata.title?.toString() == w.episode.title && w.player.isPlaying
        }
        evidence("androidSyntheticMediaKeys; pause=true; play=true; next=true; physicalHeadset=false")
    }

    @Test fun simulatedFocusLossSuppressesAndPermanentLossStaysPaused() = withWave { w ->
        val manager = w.app.getSystemService(AudioManager::class.java)
        fun request(kind: Int) = AudioFocusRequest.Builder(kind)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }
            .build()
        val transient = request(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        val permanent = request(AudioManager.AUDIOFOCUS_GAIN)
        var transientHeld = false
        var permanentHeld = false
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, main { manager.requestAudioFocus(transient) })
            transientHeld = true
            until("transient focus suppression") {
                !w.player.isPlaying && w.player.playWhenReady &&
                    w.player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            }
            val pausedPos = main {
                assertEquals(w.first.id, w.model.playback.value.track.id)
                w.player.currentPosition
            }
            SystemClock.sleep(200L)
            main { assertTrue("suppression keeps position", kotlin.math.abs(w.player.currentPosition - pausedPos) <= 150L) }
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, main { manager.abandonAudioFocusRequest(transient) })
            transientHeld = false
            until("focus gain returns to same track") { w.player.isPlaying && w.model.playback.value.track.id == w.first.id }

            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, main { manager.requestAudioFocus(permanent) })
            permanentHeld = true
            until("permanent focus loss stops transport") {
                !w.player.playWhenReady && !w.player.isPlaying && w.model.playback.value.phase == PlaybackPhase.Paused
            }
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, main { manager.abandonAudioFocusRequest(permanent) })
            permanentHeld = false
            SystemClock.sleep(350L)
            main {
                assertFalse(w.player.playWhenReady)
                assertFalse(w.player.isPlaying)
                assertEquals(w.first.id, w.model.playback.value.track.id)
                assertEquals(PlaybackPhase.Paused, w.model.playback.value.phase)
                w.controller.play()
            }
            until("explicit play after loss") { w.player.isPlaying && w.model.playback.value.track.id == w.first.id }
            evidence("audioFocus; transientSuppressed=true; sameTrackGain=true; permanentPauses=true; noAutoplay=true; explicitPlay=true")
        } finally {
            if (permanentHeld) main { manager.abandonAudioFocusRequest(permanent) }
            if (transientHeld) main { manager.abandonAudioFocusRequest(transient) }
        }
    }

    private fun command(w: LocalSession, label: String) {
        val command = SessionCommand("com.wave.music.action.$label", Bundle.EMPTY)
        val future = main { w.controller.sendCustomCommand(command, Bundle.EMPTY) }
        assertEquals(SessionResult.RESULT_SUCCESS, future.get(5, TimeUnit.SECONDS).resultCode)
    }

    private fun withWave(block: (LocalSession) -> Unit) {
        val app = inst.targetContext
        assertEquals("com.wave.music.synctest", app.packageName)
        val dir = File(app.filesDir, "audio").apply { if (!isDirectory) check(mkdirs()) }
        val files = List(2) { File.createTempFile("wave-b14-focus-", ".wav", dir).also(::silenceFixture) }
        val record = Record("wave-beta14-album", "Album sintético", "Artista sintético", "", ArtKey.Night)
        val first = Track(files[0].name, "Faixa sintética A", record, 65, listOf(record.artist))
        val episode = Track(files[1].name, "Episódio sintético B", record, 65, listOf(record.artist), isPodcast = true)
        lateinit var model: MusicModel
        var oldOffline: Boolean? = null
        var oldSkip: Boolean? = null
        var oldRepeat: RepeatMode? = null
        var oldShuffle: Boolean? = null
        var binding: ListenableFuture<MediaController>? = null
        val activity = ActivityScenario.launch<MainActivity>(
            Intent(app, MainActivity::class.java).putExtra("wave.fixture", "home-empty")
        )
        try {
            activity.onActivity {
                model = ViewModelProvider(it)[MusicModel::class.java]
                assertTrue(model.realPlayback)
                oldOffline = model.offlineOnlyMode.value
                oldSkip = model.skipSilence.value
                oldRepeat = model.playback.value.repeat
                oldShuffle = model.playback.value.shuffled
                model.setPrivateSession(true)
                model.setOfflineOnlyMode(true)
                model.setSkipSilence(false)
                if (oldShuffle == true) model.shuffle()
                repeat(3) { if (model.playback.value.repeat != RepeatMode.Off) model.repeat() }
                model.play(listOf(first, episode), first)
            }
            val bindingFuture = main {
                MediaController.Builder(app, SessionToken(app, ComponentName(app, WavePlaybackService::class.java))).buildAsync()
            }
            binding = bindingFuture
            val controller = bindingFuture.get(8, TimeUnit.SECONDS)
            val player = main { PlaybackServiceBridge.player(app) }
            until("Wave focus/session precondition on A") {
                controller.isConnected && player.isPlaying && model.playback.value.track.id == first.id &&
                    controller.mediaMetadata.title?.toString() == first.title
            }
            block(LocalSession(app, model, player, controller, first, episode))
        } finally {
            binding?.let { main { MediaController.releaseFuture(it) } }
            activity.onActivity {
                if (oldOffline != null) {
                    if (model.playback.value.playing) model.toggle()
                    oldSkip?.let(model::setSkipSilence)
                    repeat(3) { if (oldRepeat != null && model.playback.value.repeat != oldRepeat) model.repeat() }
                    if (oldShuffle != null && model.playback.value.shuffled != oldShuffle) model.shuffle()
                    oldOffline?.let(model::setOfflineOnlyMode)
                }
            }
            activity.close()
            main {
                app.stopService(Intent(app, WavePlaybackService::class.java))
                PlaybackServiceBridge.releasePlayer()
            }
            files.forEach { it.delete() }
        }
    }

    private fun silenceFixture(file: File) {
        val rate = 8_000
        val bytes = 65 * rate * 2
        val fields = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + bytes); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(bytes)
        }
        file.outputStream().use { it.write(fields.array()); it.write(ByteArray(bytes)) }
    }

    private fun <T> main(block: () -> T): T {
        val ref = AtomicReference<Result<T>>()
        inst.runOnMainSync { ref.set(runCatching(block)) }
        return ref.get().getOrThrow()
    }

    private fun until(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 6_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (main(condition)) return
            SystemClock.sleep(25L)
        }
        assertTrue("AVD condition not observed: $label", main(condition))
    }

    private fun evidence(message: String) = inst.sendStatus(2, Bundle().apply {
        putString("wave-beta14-transport", message)
    })
}

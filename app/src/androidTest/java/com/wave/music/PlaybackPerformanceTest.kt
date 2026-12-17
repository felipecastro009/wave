package com.wave.music

import android.os.Bundle
import android.os.SystemClock
import android.os.Trace
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import org.junit.Assume.assumeTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class PlaybackPerformanceTest {
    @Test fun isolatePlaybackSignals() {
        val argument = InstrumentationRegistry.getArguments().getString("playbackProbe")
        assumeTrue(argument != null)
        val arm = PlaybackProbe.Arm.valueOf(checkNotNull(argument))
        PlaybackProbe.configure(arm)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                repeat(30) {
                    if (PlaybackProbe.count("player") == 0) SystemClock.sleep(100)
                }
                check(PlaybackProbe.count("player") > 0) { "Player não montado pela sonda" }
                scenario.onActivity {
                    ViewModelProvider(it)[MusicModel::class.java].apply {
                        toggle()
                        seek(.5f)
                    }
                }
                // Give the shared element and artwork cache time to settle before recording.
                SystemClock.sleep(1_100)
                measure("wave-steady", 1) { SystemClock.sleep(1_700) }
                measure("wave-color", 2) {
                    scenario.onActivity {
                        ViewModelProvider(it)[MusicModel::class.java].apply {
                            play(Catalog.tracksFor(Catalog.records.first()))
                            seek(.5f)
                        }
                    }
                    SystemClock.sleep(1_700)
                }
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("playback-probe", arm.name)
                for (scope in listOf("root", "slider-visible", "slider-hidden")) {
                    putInt("compositions-$scope", PlaybackProbe.count(scope))
                }
            })
            PlaybackProbe.configure(null)
        }
    }

    private inline fun measure(label: String, cookie: Int, block: () -> Unit) {
        Trace.beginAsyncSection(label, cookie)
        try {
            block()
        } finally {
            Trace.endAsyncSection(label, cookie)
        }
    }
}

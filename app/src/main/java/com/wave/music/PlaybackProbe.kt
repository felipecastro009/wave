package com.wave.music

import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/** Instrumentation-only controls. The application starts with every probe inactive. */
internal object PlaybackProbe {
    enum class Arm { Baseline, Wave, Progress, Composition, Hidden, Color }

    @Volatile
    var arm: Arm? = null
        private set

    private val tick = mutableIntStateOf(0)
    private val counts = ConcurrentHashMap<String, Int>()

    val enabled get() = arm != null
    val sliderInvalidation get() = tick.intValue

    fun configure(value: Arm?) {
        arm = value
        counts.clear()
    }

    fun updateProgress(): Boolean {
        val condition = arm ?: return true
        if (condition == Arm.Composition) tick.intValue++
        return condition != Arm.Progress
    }

    fun recordComposition(scope: String) {
        counts.merge(scope, 1, Int::plus)
    }

    fun count(scope: String): Int = counts[scope] ?: 0
}

/** Debug-only root recomposition counter, reported to logcat under [TAG] every 500 ms while it changes. */
internal object RecomposeCounter {
    const val TAG = "WaveRecompose"

    @Volatile
    var enabled = false
    var root = 0
    private val scopes = ConcurrentHashMap<String, Int>()

    fun record(scope: String) {
        scopes.merge(scope, 1, Int::plus)
    }

    suspend fun report() {
        var reportedRoot = -1
        val reportedScopes = HashMap<String, Int>()
        while (true) {
            delay(500)
            if (root != reportedRoot) {
                reportedRoot = root
                Log.d(TAG, "root=$reportedRoot")
            }
            for ((scope, count) in scopes) {
                if (reportedScopes[scope] != count) {
                    reportedScopes[scope] = count
                    Log.d(TAG, "$scope=$count")
                }
            }
        }
    }
}

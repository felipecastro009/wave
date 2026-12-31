package com.wave.music

import android.Manifest
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Puts the app in the state a returning user has, so a fresh install does not hide it from the test.
 *
 * A clean install hides the app twice, and both times with a *compose tree that exists but is not
 * displayed* — which reads as "No compose hierarchies found" or as a mystery `is not displayed`:
 *
 * - `MainActivity` opens on the onboarding screen, and Home sits behind it;
 * - `MainActivity` asks for POST_NOTIFICATIONS on every launch while it is missing, and the system
 *   dialog owns the foreground window.
 *
 * This is a rule, ordered before the compose rule, because both happen in `onCreate`.
 *
 * Where the platform refuses the grant the test is **skipped**, not failed: the device forbidding a
 * grant says nothing about the app, and a red there would be read as a defect. ColorOS is such a
 * device — it rejects both this call and `adb shell pm grant`.
 */
/**
 * Runs a block with the device's animator scale at 1, then puts back whatever it was.
 *
 * A test that measures motion needs the device to move: with the scale at zero — which is how this
 * emulator is configured for stability — every animation spec collapses to `snap()` and the
 * transition under test never happens. It is scoped to the block instead of the whole suite on
 * purpose: with animations on, a playing track repaints every frame and unrelated tests stop idling.
 */
internal object Animators {
    fun <T> enabled(block: () -> T): T {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val previous = runCatching { scale(instrumentation) }.getOrNull()
        runCatching { put(instrumentation, "1") }
        return try {
            block()
        } finally {
            if (previous != null) runCatching { put(instrumentation, previous) }
        }
    }

    private fun scale(instrumentation: Instrumentation): String =
        instrumentation.uiAutomation
            .executeShellCommand("settings get global animator_duration_scale")
            .use { java.io.FileInputStream(it.fileDescriptor).bufferedReader().readText().trim() }

    private fun put(instrumentation: Instrumentation, scale: String) {
        instrumentation.uiAutomation
            .executeShellCommand("settings put global animator_duration_scale $scale").close()
    }
}

class TestHarnessRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            // Endless frame loops keep the composition busy forever, and a Compose test that can
            // never reach idle cannot assert on the screen it is looking at. Scoped and restored:
            // it is a process-wide flag, and leaving it on silently silenced the smoother for every
            // test that ran afterwards in the same process.
            val previousQuiet = MotionSystem.quietLoops
            MotionSystem.quietLoops = true
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            try {
                OnboardingPrefs.markCompleted(instrumentation.targetContext)
                if (Build.VERSION.SDK_INT >= 33) grantNotifications(instrumentation)
                base.evaluate()
            } finally {
                MotionSystem.quietLoops = previousQuiet
            }
        }
    }

    private fun grantNotifications(instrumentation: android.app.Instrumentation) {
        val context = instrumentation.targetContext
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        val granted = runCatching {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS
            )
        }.isSuccess
        assumeTrue(
            "o aparelho recusa conceder POST_NOTIFICATIONS, e sem ela o diálogo do sistema esconde o app",
            granted
        )
    }
}

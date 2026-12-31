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
 * It also silences the endless frame loops while it runs: they keep the composition busy forever, and
 * a Compose test that can never reach idle cannot assert on the screen it is looking at. The flag is
 * process-wide, so it is restored in `finally` — leaving it on silenced the position smoother for
 * every test that ran afterwards in the same process.
 *
 * Where the platform refuses the grant the test is **skipped**, not failed: the device forbidding a
 * grant says nothing about the app, and a red there would be read as a defect. ColorOS is such a
 * device — it rejects both this call and `adb shell pm grant`.
 *
 * Unlike the loop flag, the onboarding mark and the permission are **not** put back: they go to the
 * app's SharedPreferences and to the platform, so they outlive the rule, the process and a reinstall
 * with `-r` — on that APK the onboarding screen is gone until a `pm clear`. That is intended, and it
 * is why the flag is treated differently: it only had to live as long as the composition.
 */
class TestHarnessRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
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

    private fun grantNotifications(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        if (granted(context)) return
        runCatching {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS
            )
        }
        // The call returning is not the permission being given: a refusal can come back quietly, and
        // then the dialog opens, owns the window, and the test dies with "is not displayed" — which
        // reads as a defect of the app. The result is what decides.
        assumeTrue(
            "o aparelho recusa conceder POST_NOTIFICATIONS, e sem ela o diálogo do sistema esconde o app",
            granted(context)
        )
    }

    private fun granted(context: android.content.Context) =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
}

/**
 * Runs a block with the device's animator scale at 1, then puts back whatever it was.
 *
 * A test that measures motion needs the device to move: with the scale at zero — which is how this
 * emulator is configured for stability — every animation spec collapses to `snap()` and the
 * transition under test never happens. It is scoped to the block instead of the whole suite on
 * purpose: with animations on, a playing track repaints every frame and unrelated tests stop idling.
 *
 * When the current value cannot be read the block never runs and the test is **skipped**: enabling
 * the scale without knowing what to put back would leave the device animating for every test that
 * runs afterwards, which is the same leak this file already had once. A skip is a real cost here —
 * this is the suite's only motion measurement — so the skipped count belongs in the record: more
 * than the two structural skips means a proof went missing, not that it passed.
 */
internal object Animators {
    fun <T> enabled(block: () -> T): T {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val previous = runCatching { scale(instrumentation) }.getOrNull()
        // Without the current value there is nothing to put back, and forcing the scale to 1 would
        // leave the device animating for the rest of the suite. The test cannot know whether the
        // device moves, so it says so instead of failing as if the app had not animated.
        assumeTrue(
            "não foi possível ler a escala de animação do aparelho, então a transição não é mensurável",
            previous != null
        )
        val restore = requireNotNull(previous)
        runCatching { put(instrumentation, "1") }
        return try {
            block()
        } finally {
            runCatching { put(instrumentation, restore) }
        }
    }

    private fun scale(instrumentation: Instrumentation): String? =
        instrumentation.uiAutomation
            .executeShellCommand("settings get global animator_duration_scale")
            .use { descriptor ->
                java.io.FileInputStream(descriptor.fileDescriptor).use { stream ->
                    stream.bufferedReader().readText().trim().takeIf { it.isNotEmpty() }
                }
            }

    private fun put(instrumentation: Instrumentation, scale: String) {
        instrumentation.uiAutomation
            .executeShellCommand("settings put global animator_duration_scale $scale").close()
    }
}

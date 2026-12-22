package com.wave.music

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contracts that cannot be exercised on a JVM: one guards a WebView we cannot instantiate here, the
 * other guards an installer launch that needs a real `Context` and package manager. Both are asserted
 * on the source so removing the protection fails the build instead of shipping quietly.
 */
class SecurityHardeningTest {
    private val tokenWebView = MainSource.read("WavePoTokenWebView.kt")
    private val updateController = MainSource.read("UpdateController.kt")

    @Test fun thePoTokenWebViewCannotReachTheFilesystem() {
        val init = tokenWebView.substringAfter("val webViewSettings = webView.settings")
            .substringBefore("webView.addJavascriptInterface")
        assertTrue("network loads must stay blocked", init.contains("blockNetworkLoads = true"))
        assertTrue("the hardening call must actually run at init", init.contains("hardenFilesystemAccess(webViewSettings)"))

        val hardening = tokenWebView.substringAfter("private fun hardenFilesystemAccess")
            .substringBefore("@JavascriptInterface")
        assertTrue(hardening.contains("allowFileAccess = false"))
        assertTrue(hardening.contains("allowContentAccess = false"))
        assertTrue(hardening.contains("setAllowFileAccessFromFileURLs(false)"))
        assertTrue(hardening.contains("setAllowUniversalAccessFromFileURLs(false)"))
    }

    @Test fun theInstallerOnlyReceivesAReVerifiedApk() {
        val installNow = updateController.substringAfter("fun installNow(")
            .substringBefore("private fun rejectStagedInstall")
        val verifyAt = installNow.indexOf("UpdateVerifier.verifyApk(")
        val launchAt = installNow.indexOf("UpdateInstaller.launchInstaller(")
        assertTrue("installNow must re-verify the APK before launching", verifyAt >= 0)
        assertTrue("installNow must re-verify the APK before launching", launchAt > verifyAt)
        assertTrue("the re-check must compare against the hash held in ReadyToInstall", installNow.contains("ready.sha256"))
        assertTrue("a mismatch must wipe the staged file", installNow.contains("rejectStagedInstall("))
        assertTrue(
            "a mismatch must wipe the staged file",
            updateController.contains("UpdateDownloader.discardPendingUpdates(context.applicationContext.cacheDir)")
        )
    }
}

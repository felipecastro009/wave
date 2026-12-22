package com.wave.music

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contracts that cannot be exercised on a JVM: the installer launch needs a real `Context` and
 * package manager. Asserted on the source so removing the protection fails the build instead of
 * shipping quietly.
 */
class SecurityHardeningTest {
    private val updateController = MainSource.read("UpdateController.kt")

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

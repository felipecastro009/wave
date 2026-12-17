package com.wave.music

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuzoCredentialStoreTest {
    @Test fun keyIsEncryptedAtRestAndRemovedOnClear() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDir = java.io.File(context.noBackupFilesDir, "muzo-store-test-${System.nanoTime()}").apply { mkdirs() }
        val store = AndroidMuzoCredentialStore(testDir)
        val key = "test-api-key-device-123456"
        try {
            store.clear()
            assertEquals(true, store.write(key))
            assertEquals(key, store.read())
            val file = java.io.File(testDir, "muzo-key.bin")
            val raw = file.readBytes()
            assertFalse(String(raw, Charsets.ISO_8859_1).contains(key))
            store.clear()
            assertNull(store.read())
            assertFalse(file.exists())
            assertEquals(true, store.write(key, creditConsent = false))
            assertFalse(store.readCreditConsent(key))
            assertEquals(true, store.write(key, creditConsent = true))
            assertTrue(store.readCreditConsent(key))
            assertFalse(store.readLosslessPromotionConsent(key))
            assertEquals(true, store.write(key, creditConsent = true, losslessPromotionConsent = true))
            assertTrue(store.readLosslessPromotionConsent(key))
            assertEquals(true, store.write(key, creditConsent = true, losslessPromotionConsent = false))
            assertFalse(store.readLosslessPromotionConsent(key))
            assertEquals(key, store.read())
            val replacement = "test-api-key-replaced-987654"
            assertEquals(true, store.write(replacement, creditConsent = false))
            assertFalse(store.readCreditConsent(key))
            assertFalse(store.readCreditConsent(replacement))
        } finally {
            store.clear()
            testDir.deleteRecursively()
        }
    }
}

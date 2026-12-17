package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QaAuditTest {
    @Test fun trafficCategoriesAreSeparatedWithoutKeepingTheHost() {
        assertTrue(QaAudit.category("rr1.googlevideo.com") == "audio")
        assertTrue(QaAudit.category("data.kouzu.in") == "muzo")
        assertTrue(QaAudit.category("i.ytimg.com") == "images")
        assertTrue(QaAudit.category("lrclib.net") == "lyrics")
        assertTrue(QaAudit.category("generativelanguage.googleapis.com") == "ai")
        assertTrue(QaAudit.category("www.youtube.com") == "metadata")
    }

    @Test fun countersResetAndSnapshotsExposeOnlyCounters() {
        if (!QaAudit.enabled) return
        QaAudit.reset()
        QaAudit.cache("home_feed", "memory", true)
        QaAudit.cache("home_feed", "disk", false)
        QaAudit.shared("home_feed")
        QaAudit.logical("home_feed")
        QaAudit.httpStarted("metadata")
        QaAudit.httpBytes("metadata", 123)
        val snapshot = QaAudit.snapshot("unit")
        assertTrue(snapshot.contains("cacheHit=home_feed:memory=1"))
        assertTrue(snapshot.contains("cacheMiss=home_feed:disk=1"))
        assertTrue(snapshot.contains("shared=home_feed=1"))
        assertTrue(snapshot.contains("bytes=metadata=123"))
        assertFalse(snapshot.contains("youtube.com"))
        QaAudit.reset()
        val reset = QaAudit.snapshot("unit-reset")
        assertTrue(reset.contains("logical=-"))
        assertTrue(reset.contains("bytes=-"))
    }

    @Test fun qaFaultsParseOnlyInQaBuilds() {
        if (!BuildConfig.QA_FAULTS) return
        QaFaults.configure("native-youtube-fail,newpipe-fail")
        assertTrue(QaFaults.failNativeYoutube())
        assertTrue(QaFaults.failNewPipe())
        QaFaults.configure(null)
        assertFalse(QaFaults.failNativeYoutube())
        assertFalse(QaFaults.failNewPipe())
    }
}

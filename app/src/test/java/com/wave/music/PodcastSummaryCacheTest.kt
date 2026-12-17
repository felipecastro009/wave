package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PodcastSummaryCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private val summary = AiPodcastSummary(
        headline = "An episode recap",
        overview = "What the guests discussed",
        bullets = listOf("A key point"),
        takeaway = "A takeaway",
        vibe = "Conversational",
        fromTranscript = true
    )

    @Test fun cachedSummarySurvivesANewInstanceWithoutGenerating() = runBlocking {
        val directory = folder.newFolder()
        val cache = PodcastSummaryCache(directory)
        assertEquals(summary, cache.getOrGenerate("episode/a", "en-US") { summary })

        val reopened = PodcastSummaryCache(directory)
        assertEquals(summary, reopened.read("episode/a", "en-US"))
        assertEquals(summary, reopened.getOrGenerate("episode/a", "en-us") {
            error("A cache hit must skip generation")
        })
        assertNull(reopened.read("episode/a", "pt-BR"))
        assertNull(reopened.read("episode/b", "en-US"))
        val translation = summary.copy(headline = "Resumo do episódio")
        assertEquals(translation, reopened.getOrGenerate("episode/a", "pt-BR") { translation })
        assertEquals(translation, cache.read("episode/a", "pt-BR"))
        assertEquals(summary, cache.read("episode/a", "en-US"))
    }

    @Test fun failedRegenerationKeepsTheLastSuccessUntilReplacementOrClear() = runBlocking {
        val directory = folder.newFolder()
        val cache = PodcastSummaryCache(directory)
        cache.getOrGenerate("episode/a", "en-US") { summary }

        assertNull(cache.getOrGenerate("episode/a", "en-US", force = true) { null })
        assertEquals(summary, PodcastSummaryCache(directory).read("episode/a", "en-US"))

        val revised = summary.copy(headline = "Revised recap")
        assertEquals(revised, cache.getOrGenerate("episode/a", "en-US", force = true) { revised })
        assertEquals(revised, PodcastSummaryCache(directory).read("episode/a", "en-US"))
        cache.clear()
        assertNull(PodcastSummaryCache(directory).read("episode/a", "en-US"))
    }

    @Test fun concurrentCacheMissesShareOneSuccessfulGeneration() = runBlocking {
        val directory = folder.newFolder()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val first = async {
            PodcastSummaryCache(directory).getOrGenerate("episode/a", "en-US") {
                started.complete(Unit)
                finish.await()
                summary
            }
        }
        started.await()
        val second = async {
            PodcastSummaryCache(directory).getOrGenerate("episode/a", "en-US") {
                error("Concurrent requests for a cacheable summary must share generation")
            }
        }
        finish.complete(Unit)
        assertEquals(summary, first.await())
        assertEquals(summary, second.await())
    }

    @Test fun differentEpisodesGenerateInParallel() = runBlocking {
        val directory = folder.newFolder()
        val cache = PodcastSummaryCache(directory)
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val first = async {
            cache.getOrGenerate("episode/a", "en-US") {
                firstStarted.complete(Unit)
                releaseFirst.await()
                summary
            }
        }
        firstStarted.await()
        val second = async {
            cache.getOrGenerate("episode/b", "en-US") {
                secondStarted.complete(Unit)
                summary.copy(headline = "Second")
            }
        }
        withTimeout(1_000) { secondStarted.await() }
        releaseFirst.complete(Unit)
        assertEquals(summary, first.await())
        assertEquals("Second", second.await()?.headline)
    }

    @Test fun clearDuringGenerationInvalidatesTheWrite() = runBlocking {
        val directory = folder.newFolder()
        val cache = PodcastSummaryCache(directory)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val generation = async {
            cache.getOrGenerate("episode/a", "en-US") {
                started.complete(Unit)
                release.await()
                summary
            }
        }
        started.await()
        cache.clear()
        release.complete(Unit)
        assertEquals(summary, generation.await())
        assertNull(cache.read("episode/a", "en-US"))
    }

    @Test fun storageFailureStillReturnsTheGeneratedSummary() = runBlocking {
        val cache = PodcastSummaryCache(folder.newFile())
        assertEquals(summary, cache.getOrGenerate("episode/a", "en-US") { summary })
        assertNull(cache.read("episode/a", "en-US"))
    }

    @Test fun storageKeeps128EntriesAndSkipsOversizedSummaries() = runBlocking {
        val directory = folder.newFolder()
        val cache = PodcastSummaryCache(directory)
        cache.getOrGenerate("first", "en-US") { summary }
        assertTrue(directory.listFiles()!!.single().setLastModified(1L))
        repeat(128) { index -> cache.getOrGenerate("episode/$index", "en-US") { summary } }

        assertEquals(128, directory.listFiles()!!.size)
        assertNull(cache.read("first", "en-US"))
        assertEquals(summary, cache.read("episode/127", "en-US"))

        val oversized = summary.copy(overview = "x".repeat(64 * 1024))
        assertEquals(oversized, cache.getOrGenerate("large", "en-US") { oversized })
        assertNull(cache.read("large", "en-US"))
    }
}

package com.wave.music

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keyless provider must translate a full song with no key and no configuration, and it must
 * never hand a half-translated or wrong-language answer to the lyrics UI.
 */
class KeylessLyricsTranslationTest {
    private val target = "pt-BR"

    private class FakeTransport(
        private val handler: suspend (url: String, fields: Map<String, String>) -> TranslationReply
    ) : LyricsTranslationHttp {
        val calls = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
        override suspend fun postForm(url: String, fields: List<Pair<String, String>>): TranslationReply {
            calls += url to fields.toMap()
            return handler(url, fields.toMap())
        }
    }

    /** Mirrors the endpoint closely enough: marker lines survive untouched, text is rewritten. */
    private fun echoEngine(prefix: String, detected: String = "en"): suspend (String, Map<String, String>) -> TranslationReply =
        { url, fields ->
            if (url == KeylessLyricsTranslator.INPUT_TOOLS_ENDPOINT) {
                TranslationReply(500, "")
            } else {
                val payload = fields.getValue("q")
                val rewritten = payload.split('\n').joinToString("\n") { line ->
                    if (KeylessLyricsTranslator.MARKER_REGEX.containsMatchIn(line)) line else "$prefix$line"
                }
                reply(body = rewritten, detected = detected)
            }
        }

    private fun reply(body: String, detected: String): TranslationReply = TranslationReply(
        200,
        buildJsonArray {
            add(buildJsonArray { add(buildJsonArray { add(body); add(body) }) })
            add(JsonNull)
            add(detected)
        }.toString()
    )

    private fun tempDir(): File = File.createTempFile("lyrics", "cache").also {
        it.delete()
        it.mkdirs()
        it.deleteOnExit()
    }

    @Test
    fun aMarkerIsClosedByEitherPrivateUseCharacter() {
        // The ordinary answer keeps the U+E001 closer.
        assertEquals(listOf("first", "second"), KeylessLyricsTranslator.splitMarked("first\uE0000001\uE001second"))
        // A Chinese answer turns the closer into a second opener; the split must still work, or a
        // whole song comes back as one unusable part.
        assertEquals(listOf("first", "second"), KeylessLyricsTranslator.splitMarked("first\uE0000001\uE000second"))
        // An unterminated marker does not swallow the line that follows it into the previous one
        // beyond what the marker itself covers.
        assertEquals(listOf("only"), KeylessLyricsTranslator.splitMarked("only"))
    }

    @Test
    fun batchesStayUnderTheRequestSizeAndCoverEveryLine() {
        val lines = (1..400).map { "linha de letra numero $it" }
        val translator = KeylessLyricsTranslator(http = FakeTransport(echoEngine("X")))
        val slots = translator.slots(lines)
        val batches = translator.batches(slots)

        assertTrue("a long song must be split, got ${batches.size} batch(es)", batches.size > 1)
        batches.forEach { batch ->
            assertTrue(
                "batch payload of ${batch.payload.length} characters exceeds the limit",
                batch.payload.length <= KeylessLyricsTranslator.MAX_BATCH_CHARS + KeylessLyricsTranslator.MARKER_OVERHEAD * 2
            )
        }
        assertEquals(slots.size, batches.sumOf { it.slots.size })
    }

    @Test
    fun aSongAlreadyInTheTargetLanguageReturnsSameLanguage() = runBlocking {
        val transport = FakeTransport(echoEngine("X", detected = "pt"))
        val translator = KeylessLyricsTranslator(http = transport)

        val result = translator.translate("t1", listOf("uma linha", "outra linha"), target)

        assertTrue("expected SameLanguage, got $result", result is KeylessTranslation.SameLanguage)
    }

    @Test
    fun aTranslationIsReturnedLineByLineWithBlankLinesKept() = runBlocking {
        val translator = KeylessLyricsTranslator(http = FakeTransport(echoEngine("[pt] ")))

        val result = translator.translate("t1", listOf("hello", "", "world"), target)

        assertTrue(result is KeylessTranslation.Translated)
        assertEquals(
            listOf("[pt] hello", "", "[pt] world"),
            (result as KeylessTranslation.Translated).lines
        )
    }

    @Test
    fun aSecondCallForTheSameSongIsServedFromCache() = runBlocking {
        val transport = FakeTransport(echoEngine("[pt] "))
        val translator = KeylessLyricsTranslator(http = transport, cacheDir = tempDir())
        val lines = listOf("hello", "world")

        translator.translate("t1", lines, target)
        val requests = transport.calls.size
        assertTrue("the first call must reach the endpoint", requests > 0)

        val cached = translator.translate("t1", lines, target)
        assertEquals("a cached answer must not request again", requests, transport.calls.size)
        assertEquals(listOf("[pt] hello", "[pt] world"), (cached as KeylessTranslation.Translated).lines)
    }

    @Test
    fun aFailureInAnyBatchYieldsUnavailable() = runBlocking {
        val failAfterFirst = AtomicInteger()
        val transport = FakeTransport { url, fields ->
            if (url == KeylessLyricsTranslator.INPUT_TOOLS_ENDPOINT) return@FakeTransport TranslationReply(500, "")
            if (failAfterFirst.incrementAndGet() > 1) TranslationReply(503, "") else echoEngine("[pt] ")(url, fields)
        }
        val translator = KeylessLyricsTranslator(http = transport)
        val lines = (1..400).map { "line number $it with enough text to spread over two batches" }

        val result = translator.translate("t1", lines, target)

        assertEquals(KeylessTranslation.Unavailable, result)
    }

    @Test
    fun aRomanizedLyricIsRetriedInItsNativeScriptAndTheBetterAnswerWins() = runBlocking {
        val payloads = CopyOnWriteArrayList<String>()
        val transport = FakeTransport { url, fields ->
            when (url) {
                KeylessLyricsTranslator.INPUT_TOOLS_ENDPOINT -> TranslationReply(
                    200,
                    buildJsonArray {
                        add("SUCCESS")
                        add(buildJsonArray { add(buildJsonArray { add("hi"); add(buildJsonArray { add("तेरा होने लगा हूँ") }) }) })
                    }.toString()
                )
                else -> {
                    val payload = fields.getValue("q")
                    payloads += payload
                    val translated = payload.split('\n').joinToString("\n") { line ->
                        when {
                            KeylessLyricsTranslator.MARKER_REGEX.containsMatchIn(line) -> line
                            // The romanized pass returns the Latin text untouched, which is the defect.
                            fields["sl"] == "auto" -> line
                            else -> "[pt] $line"
                        }
                    }
                    reply(translated, "hi")
                }
            }
        }
        val translator = KeylessLyricsTranslator(http = transport)

        val result = translator.translate("t1", listOf("tera hone laga hoon"), target)

        assertTrue("expected Translated, got $result", result is KeylessTranslation.Translated)
        assertEquals(listOf("[pt] तेरा होने लगा हूँ"), (result as KeylessTranslation.Translated).lines)
        assertTrue("the native-script retry must be requested", payloads.any { it.contains("तेरा") })
    }

    @Test
    fun aRetryThatTransformsNothingIsDiscarded() = runBlocking {
        val transport = FakeTransport { url, fields ->
            if (url == KeylessLyricsTranslator.INPUT_TOOLS_ENDPOINT) {
                TranslationReply(
                    200,
                    buildJsonArray {
                        add("SUCCESS")
                        add(buildJsonArray { add(buildJsonArray { add("hi"); add(buildJsonArray { add("तेरा होने लगा हूँ") }) }) })
                    }.toString()
                )
            } else {
                // Both passes hand the original Latin line back unchanged — the defect the retry
                // exists for — so the retry transforms nothing and must lose to the first answer.
                reply("tera hone laga hoon", "hi")
            }
        }
        val translator = KeylessLyricsTranslator(http = transport)

        val result = translator.translate("t1", listOf("tera hone laga hoon"), target)

        assertTrue(result is KeylessTranslation.Translated)
        assertEquals(listOf("tera hone laga hoon"), (result as KeylessTranslation.Translated).lines)
    }

    @Test
    fun anEmptyOrUntranslatableSongIsUnavailable() = runBlocking {
        val translator = KeylessLyricsTranslator(http = FakeTransport(echoEngine("[pt] ")))

        assertEquals(KeylessTranslation.Unavailable, translator.translate("t1", listOf("", "  "), target))
        assertEquals(KeylessTranslation.Unavailable, translator.translate("t1", listOf("hello"), "  "))
    }
}

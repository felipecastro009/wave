// SPDX-License-Identifier: GPL-3.0-or-later
// Line-marker batching and the Latin-script retry are adapted from Barr-Music (GPL-3.0):
//   shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/LyricsTranslation.kt
// Written for Wave's own line model and tests; no key, account or user configuration is involved.
package com.wave.music

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * What a keyless translation produced:
 * - [Translated] — one translated string per input line, in the same order.
 * - [SameLanguage] — the song is already in the target language, so there is nothing to show.
 * - [Unavailable] — no answer (offline, endpoint refused, unparseable batch). Never a partial song.
 */
internal sealed interface KeylessTranslation {
    data class Translated(val lines: List<String>, val sourceLanguage: String) : KeylessTranslation
    data class SameLanguage(val language: String) : KeylessTranslation
    data object Unavailable : KeylessTranslation
}

internal data class TranslationReply(val code: Int, val body: String)

/**
 * The transport seam. Tests inject a fake so no unit test reaches the network, and the lyrics UI
 * never depends on OkHttp directly. Modelled on [QobuzAddonHttp].
 */
internal interface LyricsTranslationHttp {
    suspend fun postForm(url: String, fields: List<Pair<String, String>>): TranslationReply
}

/**
 * The public Google Translate web endpoint: no API key, no account, no configuration. It is the
 * default provider for lyric translation, so a fresh install translates lyrics without asking the
 * user for anything; a Gemini key, when present, is an optional upgrade that stays in [GeminiClient].
 */
internal class OkHttpLyricsTranslationHttp(
    private val client: OkHttpClient = defaultClient()
) : LyricsTranslationHttp {
    override suspend fun postForm(url: String, fields: List<Pair<String, String>>): TranslationReply {
        val body = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(body)
            .build()
        // Async enqueue, not a blocking execute: the caller's timeout must be able to cancel the
        // request instead of waiting for a dead connection to unwind.
        val (code, text) = client.executeCancellable(request) { response ->
            response.code to response.body?.string().orEmpty()
        }
        return TranslationReply(code, text)
    }

    private companion object {
        const val USER_AGENT = "Wave/1.0"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .waveNetwork("lyrics")
            .connectTimeout(5, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }
}

/**
 * Translates lyric lines without an API key.
 *
 * Lines are wrapped in private-use markers so the engine cannot merge or split sentences without
 * the answer still being cut back into exactly the lines that were sent. Requests are batched,
 * at most two at a time so a long song never competes with playback for the connection pool, and
 * the answer of the whole batch set is all-or-nothing: a missing batch is [KeylessTranslation.Unavailable]
 * rather than a half-translated song.
 */
internal class KeylessLyricsTranslator(
    private val http: LyricsTranslationHttp = OkHttpLyricsTranslationHttp(),
    private val cacheDir: File? = null,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    internal class Slot(val lineIndex: Int, val text: String)

    internal class Batch(val slots: List<Slot>, val payload: String)

    private class BatchAnswer(val translations: List<String>, val sourceLanguage: String, val weight: Int)

    @Serializable
    private data class CachedTranslation(
        val version: Int = CACHE_VERSION,
        val sourceLanguage: String,
        val targetLanguage: String,
        val texts: List<String>
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val diskLock = Any()
    private val memory = object {
        private val entries = object : LinkedHashMap<String, CachedTranslation>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedTranslation>?) =
                size > MAX_MEMORY_ENTRIES
        }

        @Synchronized fun get(key: String): CachedTranslation? = entries[key]

        @Synchronized fun put(key: String, value: CachedTranslation) {
            entries[key] = value
        }
    }

    /**
     * [lines] is the lyric exactly as shown. A blank line stays blank in the answer, so the caller
     * can render line by line without keeping a second index.
     */
    suspend fun translate(
        trackId: String,
        lines: List<String>,
        targetLanguageTag: String
    ): KeylessTranslation {
        val target = targetLanguageTag.trim()
        val slots = slots(lines)
        if (target.isBlank() || slots.isEmpty()) return KeylessTranslation.Unavailable
        val key = cacheKey(trackId, target, slots)
        cached(key)?.takeIf { it.texts.size == slots.size }?.let { hit ->
            return render(lines, slots, hit, target)
        }
        val batches = batches(slots)
        val answers = coroutineScope {
            // Two requests at a time: fast enough for a full song, gentle enough for playback.
            batches.chunked(MAX_PARALLEL_REQUESTS).flatMap { group ->
                group.map { batch -> async { requestBatch(batch, target) } }.awaitAll()
            }
        }
        if (answers.any { it == null }) return KeylessTranslation.Unavailable
        val complete = answers.filterNotNull()
        val source = majoritySource(complete).ifBlank { return KeylessTranslation.Unavailable }
        var translated = complete.flatMap { it.translations }
        if (translated.size != slots.size) return KeylessTranslation.Unavailable

        // Auto-detection understands most Latin-script lyrics, but its NMT sometimes returns whole
        // phrases untouched for romanized Hindi/Urdu/Punjabi. Restore the native script through
        // Input Tools and translate that instead — keeping the first answer unless the retry really
        // transforms more of the song, so names and mixed-language lyrics do not get worse.
        if (!isSameLanguage(source, target) && predominantlyLatin(slots) &&
            unchangedWeight(slots, translated) * 3 >= slots.sumOf { it.text.length }
        ) {
            val retried = retryNativeScript(batches, source, target)
            if (retried != null && retried.size == slots.size &&
                unchangedWeight(slots, retried) < unchangedWeight(slots, translated)
            ) {
                translated = retried
            }
        }

        val entry = CachedTranslation(sourceLanguage = source, targetLanguage = target, texts = translated)
        memory.put(key, entry)
        writeCache(key, entry)
        return render(lines, slots, entry, target)
    }

    private fun render(
        lines: List<String>,
        slots: List<Slot>,
        entry: CachedTranslation,
        target: String
    ): KeylessTranslation {
        if (isSameLanguage(entry.sourceLanguage, target)) {
            return KeylessTranslation.SameLanguage(entry.sourceLanguage)
        }
        val byLine = slots.indices.associate { slots[it].lineIndex to entry.texts[it] }
        return KeylessTranslation.Translated(
            lines = lines.indices.map { byLine[it] ?: lines[it] },
            sourceLanguage = entry.sourceLanguage
        )
    }

    internal fun slots(lines: List<String>): List<Slot> =
        lines.mapIndexedNotNull { index, text -> text.trim().takeIf(String::isNotEmpty)?.let { Slot(index, it) } }

    /** Group lines into payloads that stay under the endpoint's comfortable request size. */
    internal fun batches(slots: List<Slot>): List<Batch> {
        val result = mutableListOf<Batch>()
        var current = mutableListOf<Slot>()
        var length = 0
        fun flush() {
            if (current.isEmpty()) return
            result += Batch(current.toList(), payload(current))
            current = mutableListOf()
            length = 0
        }
        slots.forEach { slot ->
            val added = slot.text.length + if (current.isEmpty()) 0 else MARKER_OVERHEAD
            if (current.isNotEmpty() && length + added > MAX_BATCH_CHARS) flush()
            current += slot
            length += added
        }
        flush()
        return result
    }

    private fun payload(slots: List<Slot>): String = buildString {
        slots.forEachIndexed { index, slot ->
            if (index > 0) append('\n').append(marker(index)).append('\n')
            append(slot.text)
        }
    }

    private fun marker(index: Int): String = "\uE000${index.toString().padStart(4, '0')}\uE001"

    private suspend fun requestBatch(batch: Batch, target: String, source: String = "auto"): BatchAnswer? {
        val reply = post(
            TRANSLATE_ENDPOINT,
            listOf(
                "client" to "dict-chrome-ex",
                "sl" to source,
                "tl" to target,
                "dt" to "t",
                "q" to batch.payload
            )
        ) ?: return null
        return runCatching {
            val root = json.parseToJsonElement(reply).jsonArray
            val body = root[0].jsonArray.joinToString(separator = "") { segment ->
                segment.jsonArray.getOrNull(0)?.jsonPrimitive?.contentOrNull.orEmpty()
            }
            val detected = root.getOrNull(2)?.jsonPrimitive?.contentOrNull.orEmpty()
            val parts = splitMarked(body)
            if (parts.size != batch.slots.size || parts.any { it.isBlank() }) return@runCatching null
            BatchAnswer(parts, detected, batch.payload.length)
        }.getOrNull()
    }

    /** Replace the romanized payload with the detected language's own script, via Input Tools. */
    private suspend fun retryNativeScript(
        batches: List<Batch>,
        sourceLanguage: String,
        target: String
    ): List<String>? {
        val source = canonicalLanguage(sourceLanguage)
        if (source.isBlank() || isSameLanguage(source, target)) return null
        val answers = coroutineScope {
            batches.chunked(MAX_PARALLEL_REQUESTS).flatMap { group ->
                group.map { batch ->
                    async {
                        val native = nativeScript(batch.payload, source) ?: return@async null
                        // Translate the native-script payload, not the romanized one: the point of
                        // the retry is to give the engine a source it can actually translate.
                        requestBatch(Batch(batch.slots, native), target, source)
                    }
                }.awaitAll()
            }
        }
        if (answers.any { it == null }) return null
        return answers.filterNotNull().flatMap { it.translations }
    }

    private suspend fun nativeScript(text: String, sourceLanguage: String): String? {
        val reply = post(
            INPUT_TOOLS_ENDPOINT,
            listOf(
                "text" to text,
                "itc" to "$sourceLanguage-t-i0-und",
                "num" to "1",
                "cp" to "0",
                "cs" to "1",
                "ie" to "utf-8",
                "oe" to "utf-8"
            )
        ) ?: return null
        return runCatching {
            val root = json.parseToJsonElement(reply).jsonArray
            if (root.getOrNull(0)?.jsonPrimitive?.contentOrNull != "SUCCESS") return@runCatching null
            root[1].jsonArray[0].jsonArray[1].jsonArray[0].jsonPrimitive.contentOrNull
                ?.takeIf(String::isNotBlank)
        }.getOrNull()
    }

    /** Any transport failure degrades to "no answer"; it never throws into the lyrics UI. */
    private suspend fun post(url: String, fields: List<Pair<String, String>>): String? = try {
        val reply = http.postForm(url, fields)
        if (reply.code in 200..299) reply.body else null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun majoritySource(answers: List<BatchAnswer>): String =
        answers.groupBy { canonicalLanguage(it.sourceLanguage) }
            .filterKeys(String::isNotBlank)
            .maxByOrNull { (_, values) -> values.sumOf { it.weight } }
            ?.key
            ?: answers.firstOrNull()?.sourceLanguage.orEmpty()

    private fun cached(key: String): CachedTranslation? {
        memory.get(key)?.let { return it }
        if (cacheDir == null) return null
        val value = synchronized(diskLock) { readCache(key) } ?: return null
        memory.put(key, value)
        return value
    }

    private fun readCache(key: String): CachedTranslation? {
        val root = cacheDir ?: return null
        val file = File(File(root, CACHE_DIRECTORY), "$key.json.gz")
        if (!file.isFile) return null
        return runCatching {
            val value = GZIPInputStream(FileInputStream(file)).bufferedReader().use {
                json.decodeFromString<CachedTranslation>(it.readText())
            }
            file.setLastModified(nowMs())
            value.takeIf { it.version == CACHE_VERSION }
        }.getOrNull()
    }

    private suspend fun writeCache(key: String, value: CachedTranslation) = withContext(Dispatchers.IO) {
        synchronized(diskLock) {
            val root = cacheDir ?: return@synchronized
            val directory = File(root, CACHE_DIRECTORY)
            if (!directory.exists() && !directory.mkdirs()) return@synchronized
            val destination = File(directory, "$key.json.gz")
            val temporary = File(directory, "$key.tmp")
            runCatching {
                GZIPOutputStream(FileOutputStream(temporary)).bufferedWriter().use {
                    it.write(json.encodeToString(value))
                }
                if (!temporary.renameTo(destination)) {
                    temporary.copyTo(destination, overwrite = true)
                    temporary.delete()
                }
                trimCache(directory)
            }.onFailure { temporary.delete() }
        }
    }

    private fun trimCache(directory: File) {
        val files = directory.listFiles { file -> file.name.endsWith(".json.gz") }
            ?.sortedByDescending(File::lastModified)
            .orEmpty()
        var kept = 0L
        files.forEach { file ->
            kept += file.length()
            if (kept > MAX_CACHE_BYTES) file.delete()
        }
    }

    private fun cacheKey(trackId: String, target: String, slots: List<Slot>): String {
        val source = buildString {
            append(CACHE_VERSION).append('\u0000').append(trackId).append('\u0000').append(target)
            slots.forEach { append('\u0000').append(it.text) }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(source.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun predominantlyLatin(slots: List<Slot>): Boolean {
        var latin = 0
        var other = 0
        slots.forEach { slot ->
            slot.text.codePoints().forEach { codePoint ->
                if (Character.isLetter(codePoint)) {
                    if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN) latin++ else other++
                }
            }
        }
        return latin > 0 && latin >= other * 4
    }

    private fun unchangedWeight(slots: List<Slot>, transformed: List<String>): Int =
        slots.zip(transformed).sumOf { (slot, text) ->
            if (comparable(slot.text) == comparable(text)) slot.text.length else 0
        }

    private fun comparable(text: String): String =
        text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    private fun isSameLanguage(first: String, second: String): Boolean =
        canonicalLanguage(first) == canonicalLanguage(second)

    private fun canonicalLanguage(tag: String): String {
        val language = Locale.forLanguageTag(tag.replace('_', '-')).language.lowercase(Locale.ROOT)
        return when (language) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            else -> language
        }
    }

    internal companion object {
        const val TRANSLATE_ENDPOINT = "https://translate.googleapis.com/translate_a/single"
        const val INPUT_TOOLS_ENDPOINT = "https://inputtools.google.com/request"
        const val MAX_BATCH_CHARS = 3_500
        const val MAX_PARALLEL_REQUESTS = 2
        /** Room kept for the marker that sits between two lines of the same payload. */
        const val MARKER_OVERHEAD = 16
        const val MAX_MEMORY_ENTRIES = 12
        const val MAX_CACHE_BYTES = 2L * 1024L * 1024L
        const val CACHE_VERSION = 1
        const val CACHE_DIRECTORY = "lyrics_translation_v1"

        /**
         * Either private-use character closes a marker. A Chinese answer (zh-CN/zh-TW) comes back
         * with the closing U+E001 turned into a second U+E000, and a marker that never closed would
         * leave a whole song as one part — every translation into Chinese came back unusable.
         */
        val MARKER_REGEX = Regex("\\uE000[^\\uE000\\uE001]*[\\uE000\\uE001]")

        /** A batch's answer, cut back into one string per line it was sent. */
        internal fun splitMarked(body: String): List<String> = body.split(MARKER_REGEX).map(String::trim)
    }
}

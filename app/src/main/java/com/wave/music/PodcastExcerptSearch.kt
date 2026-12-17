package com.wave.music

import java.text.Normalizer
import java.util.Locale

data class TranscriptCue(val startMs: Long, val text: String)

/** Parses the timestamp and text from each valid WebVTT cue. */
internal fun parseWebVtt(vtt: String): List<TranscriptCue> {
    val lines = vtt.replace("\r\n", "\n").replace('\r', '\n').lines()
    val cues = mutableListOf<TranscriptCue>()
    var index = 0

    while (index < lines.size) {
        val timingLine = lines[index].takeIf { "-->" in it }
        if (timingLine == null) {
            index++
            continue
        }

        val start = timingLine.substringBefore("-->").trim()
        val startMs = parseVttTime(start)
        index++
        val text = mutableListOf<String>()
        while (index < lines.size && lines[index].isNotBlank()) {
            text += lines[index].replace(captionTags, "").trim()
            index++
        }
        val excerpt = text.joinToString(" ").trim()
        if (startMs != null && excerpt.isNotEmpty()) {
            cues += TranscriptCue(startMs, excerpt)
        }
    }
    return cues
}

/** Returns matching cue excerpts, with the timestamp supplied by the VTT cue. */
internal fun searchPodcastExcerpts(cues: List<TranscriptCue>, query: String): List<TranscriptCue> {
    val terms = searchWords(query).filterNot { it in searchStopWords }.toSet()
    if (terms.isEmpty()) return emptyList()

    return cues.asSequence()
        .filter { searchWords(it.text).toSet().containsAll(terms) }
        .distinctBy { it.startMs / 1_000 }
        .take(5)
        .toList()
}

private val vttTime = Regex("""(?:(\d{2,}):)?([0-5]\d):([0-5]\d)\.(\d{3})""")
private val captionTags = Regex("<[^>]+>")
private val searchTerm = Regex("""[\p{L}\p{N}]+""")
private val searchStopWords = setOf(
    "onde", "fala", "falam", "sobre", "de", "do", "da", "o", "a", "os", "as",
    "where", "they", "talk", "about", "the", "an"
)

private fun parseVttTime(value: String): Long? {
    val (hours, minutes, seconds, milliseconds) = vttTime.matchEntire(value)?.destructured ?: return null
    val hourCount = if (hours.isEmpty()) 0 else hours.toLongOrNull()?.takeIf { it <= 100_000 } ?: return null
    return (hourCount * 3600 + minutes.toLong() * 60 + seconds.toLong()) * 1000 + milliseconds.toLong()
}

private fun searchWords(value: String): Sequence<String> {
    val normalized = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
    return searchTerm.findAll(normalized).map { it.value }
}

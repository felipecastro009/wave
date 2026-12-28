package com.wave.music

import java.util.Locale

// Recognised qualifiers are parsed only from bracketed/dash segments, or from a clear trailing
// version phrase. A bare word such as "Live" inside an ordinary title/artist name is not enough.
private val titleBrackets = Regex("""\(([^)]*)\)|\[([^\]]*)\]""")
private val trailingSeparator = Regex("""\s+[-–—|]\s+""")
private val creditSeparator = Regex(
    """\s*[,;&、]\s*|\s+(?:e|and|y)\s+|\s+(?:feat\.?|ft\.?|part\.?|participa[cç][aã]o)\s+""",
    RegexOption.IGNORE_CASE
)
private val markerRegex = Regex(
    """\b(ao vivo|en vivo|en directo|live|acustico|acustica|acoustic|unplugged|instrumental|playback|remasterizado|remasterizada|remastered|remaster|remixed|remix|rmx)\b""",
    RegexOption.IGNORE_CASE
)
private val liveRemainder = Regex("""^(?:at|in|from|em|no|na)\b""")
private val compactSpaces = Regex("""\s+""")
private val editorialPhrases = listOf(
    "official audio", "official music video", "official lyric video", "official video",
    "clipe oficial", "video oficial", "audio oficial", "lyric video", "visualizer"
)
private val stopWords = setOf(
    "ao", "vivo", "en", "directo", "live", "at", "in", "from", "em", "no", "na",
    "de", "do", "da", "by", "acustico", "acustica", "acoustic", "unplugged", "instrumental",
    "playback", "remaster", "remastered", "remasterizado", "remasterizada", "remixed",
    "remix", "rmx", "version", "versao", "gravado", "recorded"
)
private val edgeConnectors = setOf("e", "and", "y", "o", "the")
private val featuredTokens = setOf("feat", "ft", "part", "participacao")

internal data class RecordingKeys(val title: String, val artist: String, val version: String)

private data class ParsedVersion(val markers: Set<String>, val qualifier: String)
private data class ParsedTitle(val title: String, val versions: Map<String, MutableSet<String>>)

internal const val RECORDING_DURATION_TOLERANCE_SECONDS = 3

internal fun recordingCredits(track: Track): Set<String> =
    track.artists.asSequence()
        .flatMap { creditParts(it).asSequence() }
        .filter(String::isNotBlank)
        .toSet()

internal fun recordingTitleKey(track: Track): String = recordingKeys(track).title

internal fun recordingArtistKey(track: Track): String = recordingKeys(track).artist

internal fun recordingVersionKey(track: Track): String = recordingKeys(track).version

internal fun recordingKeys(track: Track): RecordingKeys {
    val credits = recordingCredits(track)
    val parsed = parseTitle(track.title, credits)
    val versions = mutableMapOf<String, MutableSet<String>>()
    parsed.versions.forEach { (key, values) -> versions.getOrPut(key) { linkedSetOf() }.addAll(values) }
    parseVersionSegment(DiversityEngine.normalizeText(track.record.name))?.let { addVersions(versions, it) }
    return RecordingKeys(
        title = parsed.title,
        artist = credits.sorted().joinToString("+"),
        version = formatVersions(versions)
    )
}

internal fun recordingTitleForText(rawTitle: String): String = parseTitle(rawTitle, emptySet()).title

/**
 * The identity a listening event stores in `play_events.recordingKey`.
 *
 * It is deliberately the same key the engine already folds uploads and versions with. A second
 * definition of "same recording" would drift from the one the ranker uses, and the metric would then
 * be consolidating by a rule nothing else in the app obeys — a number measured against a phantom.
 *
 * When the title or the credit is missing the key falls back to the track id, so the row becomes its
 * own recording. Grouping every uncredited file under one empty key would be worse than not grouping
 * it: the count would claim a single recording heard N times.
 */
internal fun eventRecordingKey(track: Track): String = DiversityEngine.canonicalTrackKey(track)

/**
 * True when two distinct IDs carry the same recording. Known durations act as a secondary check;
 * an unknown duration never blocks a title/artist/version match.
 */
internal fun sameRecording(a: Track, b: Track): Boolean {
    if (a.id == b.id) return true
    if (DiversityEngine.canonicalTrackKey(a) != DiversityEngine.canonicalTrackKey(b)) return false
    if (a.seconds <= 0 || b.seconds <= 0) return true
    return kotlin.math.abs(a.seconds - b.seconds) <= RECORDING_DURATION_TOLERANCE_SECONDS
}

/**
 * Insertion set for automatic selection. A known duration is a secondary hint for callers that
 * need to resolve ambiguous edits, but an explicit title/artist/version key is not split into
 * different recordings just because an upload runs longer or shorter.
 */
internal class RecordingIdentitySet {
    private val ids = HashSet<String>()
    private val keys = HashSet<String>()

    fun add(track: Track): Boolean {
        if (!ids.add(track.id)) return false
        return keys.add(DiversityEngine.canonicalTrackKey(track))
    }
}

private fun parseTitle(rawTitle: String, credits: Set<String>): ParsedTitle {
    val folded = DiversityEngine.foldAscii(rawTitle)
    val versions = linkedMapOf<String, MutableSet<String>>()
    val base = StringBuilder()
    var cursor = 0
    titleBrackets.findAll(folded).forEach { match ->
        base.append(folded, cursor, match.range.first)
        val content = match.groupValues[1].ifEmpty { match.groupValues[2] }
        if (!classifyTitleSegment(content, credits, versions)) {
            base.append(' ').append(content).append(' ')
        } else {
            base.append(' ')
        }
        cursor = match.range.last + 1
    }
    base.append(folded, cursor, folded.length)
    val parts = base.toString().split(trailingSeparator)
    val kept = ArrayList<String>(parts.size)
    if (parts.isNotEmpty()) kept += parts.first()
    var versionTail: StringBuilder? = null
    for (part in parts.drop(1)) {
        val partWords = DiversityEngine.normalizeText(part)
        if (partWords.isBlank()) continue
        val version = parseVersionSegment(partWords)
        if (version != null) {
            versionTail = (versionTail ?: StringBuilder()).apply {
                if (isNotEmpty()) append(' ')
                append(partWords)
            }
            continue
        }
        val isNoise = isEditorial(partWords) || isFeatureOrPart(partWords) ||
            credits.isNotEmpty() && creditParts(part).let { it.isNotEmpty() && credits.containsAll(it) }
        if (isNoise) continue
        val tail = versionTail
        if (tail != null) tail.append(' ').append(partWords) else kept += part
    }
    versionTail?.let { tail ->
        parseVersionSegment(DiversityEngine.normalizeText(tail.toString()))?.let { addVersions(versions, it) }
    }
    var words = DiversityEngine.normalizeText(kept.joinToString(" "))
    words = removeEditorialPhrases(words)
    words = removeFeatureSuffix(words)
    words = removeTrailingVersion(words, versions)
    return ParsedTitle(words, versions)
}

private fun classifyTitleSegment(
    raw: String,
    credits: Set<String>,
    versions: MutableMap<String, MutableSet<String>>
): Boolean {
    val words = DiversityEngine.normalizeText(raw)
    if (words.isBlank()) return true
    if (isEditorial(words)) return true
    parseVersionSegment(words)?.let {
        addVersions(versions, it)
        return true
    }
    if (isFeatureOrPart(words)) return true
    if (credits.isNotEmpty()) {
        val parts = creditParts(raw)
        if (parts.isNotEmpty() && credits.containsAll(parts)) return true
    }
    return false
}

private fun parseVersionSegment(words: String): ParsedVersion? {
    if (words.isBlank()) return null
    val markers = linkedSetOf<String>()
    markerRegex.findAll(words).forEach { match ->
        val type = markerType(match.value) ?: return@forEach
        if (type == "live" && match.value.equals("live", ignoreCase = true)) {
            val remainder = words.substring(match.range.last + 1).trim()
            if (remainder.isNotEmpty() && !remainder.matches(Regex("""\d{4}""")) && !liveRemainder.containsMatchIn(remainder)) {
                return@forEach
            }
        }
        markers += type
    }
    if (markers.isEmpty()) return null
    val filtered = words.split(' ').filterNot { it in stopWords }
        .dropWhile { it in edgeConnectors }
        .dropLastWhile { it in edgeConnectors }
    return ParsedVersion(markers, filtered.joinToString(" "))
}

private fun markerType(value: String): String? = when (value.lowercase(Locale.ROOT)) {
    "ao vivo", "en vivo", "en directo", "live" -> "live"
    "acustico", "acustica", "acoustic", "unplugged" -> "acoustic"
    "instrumental" -> "instrumental"
    "playback" -> "playback"
    "remaster", "remastered", "remasterizado", "remasterizada" -> "remaster"
    "remix", "remixed", "rmx" -> "remix"
    else -> null
}

private fun addVersions(target: MutableMap<String, MutableSet<String>>, parsed: ParsedVersion) {
    parsed.markers.forEach { marker ->
        target.getOrPut(marker) { linkedSetOf() }.add(parsed.qualifier)
    }
}

private fun formatVersions(versions: Map<String, Set<String>>): String =
    versions.toSortedMap().entries.joinToString("+") { (marker, values) ->
        val qualifiers = values.filter(String::isNotBlank).distinct().sorted()
        if (qualifiers.isEmpty()) marker else marker + ":" + qualifiers.joinToString("|")
    }

private fun removeEditorialPhrases(words: String): String {
    var result = words
    editorialPhrases.forEach { phrase ->
        result = result.replace(Regex("""(^|\s)${Regex.escape(phrase)}($|\s)"""), " ")
    }
    return compactSpaces.replace(result, " ").trim()
}

private fun removeFeatureSuffix(words: String): String {
    val tokens = words.split(' ').filter(String::isNotEmpty)
    val index = tokens.indexOfFirst { it in featuredTokens }
    if (index < 0) return words
    val remainder = tokens.drop(index + 1)
    val marker = tokens[index]
    if (marker == "part" && remainder.isNotEmpty() && remainder.all { it.toIntOrNull() != null }) {
        return words
    }
    if (remainder.isEmpty()) return words.takeIf { index > 0 && tokens.take(index).isNotEmpty() }
        ?.let { tokens.take(index).joinToString(" ") } ?: words
    return tokens.take(index).joinToString(" ")
}

private fun removeTrailingVersion(
    words: String,
    versions: MutableMap<String, MutableSet<String>>
): String {
    if (words.isBlank()) return words
    markerRegex.findAll(words).forEach { match ->
        if (match.range.first == 0) return@forEach
        val type = markerType(match.value) ?: return@forEach
        if (type == "live" && match.value.equals("live", ignoreCase = true)) {
            val remainder = words.substring(match.range.last + 1).trim()
            if (remainder.isNotEmpty() && !remainder.matches(Regex("""\d{4}""")) && !liveRemainder.containsMatchIn(remainder)) {
                return@forEach
            }
        }
        val suffix = words.substring(match.range.first)
        val parsed = parseVersionSegment(suffix) ?: return@forEach
        addVersions(versions, parsed)
        return words.substring(0, match.range.first).trim()
    }
    return words
}

private fun isEditorial(words: String): Boolean =
    editorialPhrases.any { phrase ->
        words == phrase || words.startsWith("$phrase ") || words.endsWith(" $phrase") || words.contains(" $phrase ")
    } || words.startsWith("from ")

private fun isFeatureOrPart(words: String): Boolean {
    val tokens = words.split(' ').filter(String::isNotEmpty)
    val index = tokens.indexOfFirst { it in featuredTokens }
    if (index < 0) return false
    val remainder = tokens.drop(index + 1)
    if (tokens[index] == "part" && remainder.isNotEmpty() && remainder.all { it.toIntOrNull() != null }) return false
    return true
}

private fun creditParts(raw: String): Set<String> =
    DiversityEngine.foldAscii(raw).split(creditSeparator)
        .map { DiversityEngine.normalizeText(it) }
        .filter(String::isNotBlank)
        .toSet()

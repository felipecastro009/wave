package com.wave.music

/**
 * Release bodies arrive as GitHub-flavoured Markdown. The update sheet renders them as a short
 * plain-text excerpt, so headings, emphasis, bullets, links and code markers are normalised here
 * instead of leaking raw syntax into the UI.
 */
internal object ReleaseNotes {
    internal const val DEFAULT_MAX_LINES = 4

    internal data class Segment(val text: String, val bold: Boolean)

    internal data class Line(
        val segments: List<Segment>,
        val heading: Boolean = false,
        val bullet: Boolean = false
    ) {
        val text: String get() = segments.joinToString("") { it.text }
    }

    private val HEADING = Regex("^#{1,6}\\s*(.+)$")
    private val BULLET = Regex("^[-*+]\\s+(.+)$")
    private val ORDERED = Regex("^\\d+[.)]\\s+(.+)$")
    private val RULE = Regex("^([-*_])\\1{2,}$")
    private val FENCE = Regex("^```.*$")
    private val LINK = Regex("!?\\[([^\\]]*)]\\([^)]*\\)")
    private val HTML_TAG = Regex("</?[a-zA-Z][a-zA-Z0-9]*(\\s[^>]*)?/?>")
    private val INLINE_MARKERS = listOf("**", "__", "~~")
    private const val CODE_OPEN = '\u0000'
    private const val CODE_CLOSE = '\u0001'

    internal fun parse(
        raw: String,
        maxLines: Int = DEFAULT_MAX_LINES,
        dropHeadings: Set<String> = emptySet()
    ): List<Line> {
        if (raw.isBlank() || maxLines <= 0) return emptyList()
        val dropped = dropHeadings.map { normalizeHeading(it) }.toSet()
        val result = mutableListOf<Line>()
        var inFence = false

        for (rawLine in raw.lineSequence()) {
            val trimmed = rawLine.trim()
            if (FENCE.matches(trimmed)) {
                inFence = !inFence
                continue
            }
            if (inFence) continue
            if (trimmed.isEmpty() || RULE.matches(trimmed)) continue
            if (trimmed.startsWith("<!--")) continue

            var content = trimmed.removePrefix(">").trim()
            if (content.isEmpty()) continue

            var heading = false
            val headingMatch = HEADING.matchEntire(content)
            if (headingMatch != null) {
                content = headingMatch.groupValues[1].trim()
                if (content.isEmpty()) continue
                if (normalizeHeading(content) in dropped) continue
                heading = true
            }

            var bullet = false
            if (!heading) {
                val bulletMatch = BULLET.matchEntire(content) ?: ORDERED.matchEntire(content)
                if (bulletMatch != null) {
                    content = bulletMatch.groupValues[1].trim()
                    bullet = true
                }
            }

            val segments = inlineSegments(content).let { parsed ->
                // Headings are shown as emphasised lines, so their text carries the same weight.
                if (heading) parsed.map { it.copy(bold = true) } else parsed
            }
            if (segments.all { it.text.isBlank() }) continue
            result += Line(segments, heading = heading, bullet = bullet)
            if (result.size >= maxLines) break
        }
        return result
    }

    private fun inlineSegments(raw: String): List<Segment> {
        // Inline code is literal: protect it before stripping links and HTML so `<cache-path>`
        // survives while real markup does not.
        val codes = mutableListOf<String>()
        val guarded = StringBuilder()
        var cursor = 0
        while (cursor < raw.length) {
            if (raw[cursor] == '`') {
                val close = raw.indexOf('`', cursor + 1)
                if (close > cursor) {
                    codes += raw.substring(cursor + 1, close)
                    guarded.append(CODE_OPEN).append(codes.lastIndex).append(CODE_CLOSE)
                    cursor = close + 1
                    continue
                }
            }
            guarded.append(raw[cursor])
            cursor++
        }
        val stripped = LINK.replace(HTML_TAG.replace(guarded.toString(), "")) { it.groupValues[1] }
        val cleaned = Regex("$CODE_OPEN(\\d+)$CODE_CLOSE").replace(stripped) { match ->
            codes.getOrNull(match.groupValues[1].toIntOrNull() ?: -1).orEmpty()
        }
        val segments = mutableListOf<Segment>()
        val buffer = StringBuilder()
        var bold = false

        fun flush() {
            if (buffer.isNotEmpty()) {
                segments += Segment(buffer.toString(), bold)
                buffer.setLength(0)
            }
        }

        var index = 0
        while (index < cleaned.length) {
            val marker = INLINE_MARKERS.firstOrNull { cleaned.startsWith(it, index) }
            if (marker == null) {
                buffer.append(cleaned[index])
                index++
                continue
            }
            if (marker == "**" || marker == "__") {
                flush()
                bold = !bold
            }
            // Strikethrough and inline-code markers are dropped but keep their text.
            index += marker.length
        }
        flush()
        val merged = mutableListOf<Segment>()
        for (segment in segments) {
            val text = segment.text.replace(Regex("\\s+"), " ")
            if (text.isEmpty()) continue
            val previous = merged.lastOrNull()
            if (previous != null && previous.bold == segment.bold) {
                merged[merged.lastIndex] = previous.copy(text = previous.text + text)
            } else {
                merged += Segment(text, segment.bold)
            }
        }
        if (merged.isEmpty()) return emptyList()
        merged[0] = merged[0].copy(text = merged[0].text.trimStart())
        val lastIndex = merged.lastIndex
        merged[lastIndex] = merged[lastIndex].copy(text = merged[lastIndex].text.trimEnd())
        return merged.filter { it.text.isNotEmpty() }
    }

    private fun normalizeHeading(value: String): String =
        value.lowercase().filter { it.isLetterOrDigit() }
}

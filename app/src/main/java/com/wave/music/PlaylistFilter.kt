package com.wave.music

import java.text.Normalizer
import java.util.Locale

private val DIACRITICS = Regex("\\p{Mn}+")

/**
 * The picker field both filters and names a new playlist, so the match has to be forgiving: someone
 * typing "caja" is looking for "Cajá", and "Lofi" has to find "Lofi Nordestino" wherever it starts.
 * An empty query keeps every playlist, which is what an untouched field means.
 */
internal fun playlistMatchesQuery(name: String, query: String): Boolean {
    val needle = normalizeForSearch(query)
    return needle.isEmpty() || normalizeForSearch(name).contains(needle)
}

/** Trims, drops diacritics and lowercases; the search is about finding, not about spelling. */
internal fun normalizeForSearch(text: String): String =
    Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
        .replace(DIACRITICS, "")
        .lowercase(Locale.ROOT)

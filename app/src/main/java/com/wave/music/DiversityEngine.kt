// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import java.text.Normalizer
import java.util.Locale

/**
 * Shared automatic-selection policy: one recording identity, artist cooldown, disliked/session
 * filtering, and a frozen horizon so adaptive queue updates never mutate the next two tracks.
 */
internal object DiversityEngine {
    const val DEFAULT_ARTIST_COOLDOWN = 4
    const val FROZEN_HORIZON_COUNT = 2

    /** Marks a key whose name folds to nothing, so the punctuation itself is the identity. */
    private const val SYMBOLIC_PREFIX = "sym:"

    private val combiningMarks = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val nonWord = Regex("[^\\p{L}\\p{N}]+")
    private val whitespaceRun = Regex("\\s+")
    private val creditWords = Regex(
        """\s*[,;&、]\s*|\s+(?:feat\.?|ft\.?|part\.?|participa[cç][aã]o|e|and|y)\s+""",
        RegexOption.IGNORE_CASE
    )
    private val lowValueVariant = Regex(
        """\b(?:karaoke|slowed|sped\s+up|8d\s+audio|reverb|nightcore|chipmunk|backing\s+track)\b""",
        RegexOption.IGNORE_CASE
    )

    internal fun foldAscii(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(combiningMarks, "")
            .lowercase(Locale.ROOT)

    /** Accent/case/punctuation normalization that keeps letters and digits from every script. */
    internal fun normalizeText(raw: String): String =
        nonWord.replace(foldAscii(raw), " ").trim()

    /**
     * Who gets the cooldown: the first name of the credit. "Zé Neto & Cristiano" and a solo
     * "Zé Neto" share it, which is the point — the queue spaces the lead artist out.
     */
    internal fun primaryArtistKey(track: Track): String {
        val raw = track.artists.firstOrNull { it.isNotBlank() } ?: track.artistLabel
        val first = raw.split(creditWords, limit = 2).firstOrNull().orEmpty()
        return normalizeText(first)
    }

    /**
     * Who the taste profile and the artist exclusion are about. The **whole** credit, folded, with
     * the credit split on the same separators [primaryArtistKey] uses and repeated names removed:
     * `"Zé Neto & Cristiano"`, `["Zé Neto", "Cristiano"]` and `"Zé Neto feat. Cristiano"` all fold to
     * `ze neto cristiano`, while a solo `Zé Neto` stays a different artist.
     *
     * Not interchangeable with [primaryArtistKey]: the profile filed the full credit and the ranker
     * queried the first name, so every act billed with an `&` or a `feat.` scored zero familiarity.
     */
    internal fun artistIdentity(track: Track): String = artistIdentity(artistCreditText(track))

    /**
     * The credit as one string, in the exact shape [artistIdentity] splits: artists joined by
     * `", "`, falling back to the label. Anything that stores a credit for later folding — the play
     * history does — must store this, not its own join, or the stored text and the ranker's key
     * drift apart and the affinity silently reads zero.
     */
    internal fun artistCreditText(track: Track): String =
        track.artists.filter { it.isNotBlank() }.joinToString(", ").ifBlank { track.artistLabel.trim() }

    /**
     * Same fold as [artistIdentity] for a name that arrives as text, such as a stored exclusion.
     * **Idempotent**: folding an already-folded key returns that key. The exclusion set persists
     * these keys and folds them again on every start, so a second pass over `sym:!!!` used to strip
     * it to `sym`, match no candidate, and quietly drop the listener's block on the next launch.
     */
    internal fun artistIdentity(rawName: String): String {
        val name = rawName.trim()
        if (name.length > SYMBOLIC_PREFIX.length && name.startsWith(SYMBOLIC_PREFIX)) return name
        val folded = normalizeText(creditParts(name).joinToString(" "))
        if (folded.isNotBlank()) return folded
        // A name made only of symbols — "!!!", "†††" — loses every character to the fold above.
        // Returning the empty key collapsed those artists into one another and silently dropped
        // their exclusion; keeping the punctuation makes each of them its own identity.
        val literal = foldAscii(name).replace(whitespaceRun, " ").trim()
        return if (literal.isBlank()) "" else SYMBOLIC_PREFIX + literal
    }

    /**
     * The exclusion set as it comes out of storage, folded **once**.
     *
     * Sets written before the folding fix hold raw names — sometimes only the first name of the
     * credit — and have to be folded on load. Sets written since already hold keys and must be
     * taken as they are, because the fold is not idempotent: `R.E.M.` folds to `r e m`, whose lone
     * `e` reads as a credit separator on a second pass, leaving `r m` and matching no candidate.
     */
    internal fun foldStoredExclusions(stored: Set<String>, alreadyFolded: Boolean): Set<String> =
        if (alreadyFolded) stored.filter { it.isNotBlank() }.toSet()
        else stored.map { artistIdentity(it) }.filter { it.isNotBlank() }.toSet()

    /** The credit split into names: separators and `feat.`-style words, blanks dropped, deduplicated. */
    private fun creditParts(rawName: String): List<String> =
        rawName.split(creditWords)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { normalizeText(it) }

    internal fun canonicalTitle(rawTitle: String): String = recordingTitleForText(rawTitle)

    internal fun canonicalTrackKey(track: Track): String {
        val keys = recordingKeys(track)
        return if (keys.title.isBlank() || keys.artist.isBlank()) track.id
        else "${keys.title}|${keys.artist}|${keys.version}"
    }

    internal fun isLowValueVariant(title: String): Boolean = lowValueVariant.containsMatchIn(foldAscii(title))

    /**
     * Index in [queue] where adaptive queue rewrites are allowed to begin.
     * Tracks in `(currentIndex + 1)..<(frozenHorizonTailStart)` stay locked so Up Next never jumps unexpectedly.
     */
    internal fun frozenHorizonTailStart(
        currentIndex: Int,
        queueSize: Int,
        frozenCount: Int = FROZEN_HORIZON_COUNT
    ): Int = (currentIndex + 1 + frozenCount.coerceAtLeast(0)).coerceIn(0, queueSize.coerceAtLeast(0))

    internal fun selectBatch(
        candidates: List<Track>,
        existingQueue: List<Track>,
        seedTrack: Track? = existingQueue.lastOrNull(),
        dislikedIds: Set<String> = emptySet(),
        earlySkippedIds: Set<String> = emptySet(),
        excludedArtistKeys: Set<String> = emptySet(),
        recentHistory: List<Track> = emptyList(),
        minArtistGap: Int = DEFAULT_ARTIST_COOLDOWN,
        limit: Int = SIMILAR_BATCH
    ): List<Track> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()
        val seedAllowsLowValue = seedTrack != null && isLowValueVariant(seedTrack.title)
        val identity = RecordingIdentitySet()
        existingQueue.forEach(identity::add)
        recentHistory.forEach(identity::add)
        seedTrack?.let(identity::add)

        val recentArtists = ArrayDeque<String>(minArtistGap + 1).apply {
            val chronological = recentHistory + existingQueue
            chronological.takeLast(minArtistGap.coerceAtLeast(0)).forEach { track ->
                val artist = primaryArtistKey(track)
                if (artist.isNotBlank()) addLast(artist)
            }
        }

        val eligible = ArrayList<EligibleTrack>(candidates.size)
        for (track in candidates) {
            if (track.isPodcast || !track.available) continue
            if (track.id in dislikedIds || track.id in earlySkippedIds) continue
            // The exclusion is keyed by the whole credit (see artistIdentity), the cooldown by the
            // first name (primaryArtistKey). Comparing the exclusion against the cooldown key was
            // why a blocked duo kept playing.
            if (excludedArtistKeys.isNotEmpty() && artistIdentity(track) in excludedArtistKeys) continue
            if (!seedAllowsLowValue && isLowValueVariant(track.title)) continue
            if (!identity.add(track)) continue
            eligible += EligibleTrack(track, primaryArtistKey(track))
        }
        if (eligible.isEmpty()) return emptyList()

        val remaining = eligible.toMutableList()
        val selected = ArrayList<Track>(limit)
        while (selected.size < limit && remaining.isNotEmpty()) {
            var chosen = -1
            var fallback = -1
            var fallbackAge = Int.MAX_VALUE
            for (index in remaining.indices) {
                val artist = remaining[index].artist
                if (artist.isBlank() || artist !in recentArtists) {
                    chosen = index
                    break
                }
                val age = recentArtists.lastIndexOf(artist)
                if (age < fallbackAge) {
                    fallbackAge = age
                    fallback = index
                }
            }
            val index = if (chosen >= 0) chosen else fallback
            if (index < 0) break
            val picked = remaining.removeAt(index)
            selected += picked.track
            if (picked.artist.isNotBlank() && minArtistGap > 0) {
                if (recentArtists.size >= minArtistGap) recentArtists.removeFirst()
                recentArtists.addLast(picked.artist)
            }
        }
        return selected
    }

    private data class EligibleTrack(val track: Track, val artist: String)
}

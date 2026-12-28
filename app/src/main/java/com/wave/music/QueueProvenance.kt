package com.wave.music

/**
 * Where one entry came from: the policy that produced it, versioned, and the position the catalog
 * offered it at.
 *
 * [sourceRank] is `-1` for an entry the catalog did not offer — a choice made in the interface, an
 * entry appended from the history, a restored queue. When it is not `-1` it is the position in the
 * response of the entry's own seed, read before the merge, the score and the diversity pass: the
 * catalog's opinion of the track, not the one we gave it back. The seed is not kept, so two equal
 * ranks from different seeds are indistinguishable — enough for "does a low rank turn into a skip",
 * and another column the day that stops being enough. See
 * `docs/research/recommendation-engine/17-evaluation-metrics.md`.
 */
internal data class EntryOrigin(val strategyId: String, val sourceRank: Int) {
    companion object {
        /** Nothing declared this entry. Both values are the columns' own defaults. */
        val Unknown = EntryOrigin(PlayStrategy.UNKNOWN, -1)
    }
}

/**
 * Who produced each entry of the queue the engine installed, indexed by entry id.
 *
 * The index follows one queue generation at a time. Shuffling, moving an entry up, removing one and
 * dropping an unavailable track all keep the ids, so they keep their origin; a new selection reuses
 * `play:0` with a new generation and must not inherit it. [installed] and [selectionMoved] are how
 * the caller says which of the two happened: playing an entry that is already in the queue changes
 * the generation without changing the queue, and the playback state alone cannot tell that apart
 * from a new selection.
 *
 * A generation nobody declared is adopted as unknown. A queue restored after the process died comes
 * back with the same entry ids and no origin, and calling it `manual` would file the restore under
 * the choices the interface made.
 */
internal class QueueProvenance(private val capacity: Int = CAPACITY) {
    private var generation = 0L
    private var defaultOrigin = EntryOrigin.Unknown
    // Insertion-ordered so the ceiling drops the oldest entry, not an arbitrary one.
    private val origins = LinkedHashMap<String, EntryOrigin>()

    /** The generation these origins belong to. */
    val installedGeneration: Long get() = generation

    /** A queue the engine installed: nothing known about the previous one is still true. */
    fun installed(generation: Long, strategyId: String) {
        this.generation = generation
        defaultOrigin = EntryOrigin(strategyId, -1)
        origins.clear()
    }

    /** The same queue selected again: the ids and their origins survive, the generation does not. */
    fun selectionMoved(generation: Long) {
        this.generation = generation
    }

    /** Declares one entry. A generation this object was not told about is adopted as unknown. */
    fun record(generation: Long, entryId: String, origin: EntryOrigin) {
        adopt(generation)
        // Re-inserting moves the entry to the end, so the ceiling evicts by last touch, not by first.
        origins.remove(entryId)
        origins[entryId] = origin
        if (origins.size > capacity) origins.remove(origins.keys.first())
    }

    /** The origin of [entryId] in [generation], or the queue's default when nothing declared it. */
    fun originOf(generation: Long, entryId: String): EntryOrigin {
        adopt(generation)
        return origins[entryId] ?: defaultOrigin
    }

    private fun adopt(generation: Long) {
        if (generation == this.generation) return
        this.generation = generation
        defaultOrigin = EntryOrigin.Unknown
        origins.clear()
    }

    companion object {
        /**
         * Entries kept before the oldest is dropped. A queue is tens of entries; the ceiling is here
         * so a long session that keeps appending and removing cannot grow the map without bound.
         */
        const val CAPACITY = 512
    }
}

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
 * `play:0` with a new generation and must not inherit it. [installed], [declaring] and [reselecting]
 * are how the caller says which of the three happened: a queue installed with a policy, a queue
 * replaced by a new selection, and the same queue selected again — playing an entry that is already
 * in the queue changes the generation without changing the queue, and the playback state alone
 * cannot tell that apart from a new selection.
 *
 * A generation nobody declared is adopted as unknown. A queue restored after the process died comes
 * back with the same entry ids and no origin, and calling it `manual` would file the restore under
 * the choices the interface made. Adoption only moves forward: a read of a generation older than the
 * installed one is a close that arrived late, and it answers unknown without touching the index.
 */
internal class QueueProvenance(private val capacity: Int = CAPACITY) {
    /** What a queue install declares about itself: the policy and the rank of each entry it brings. */
    private data class Declaration(val strategyId: String, val ranks: Map<String, Int>)

    private var generation = 0L
    private var defaultOrigin = EntryOrigin.Unknown
    private var declaration: Declaration? = null
    /**
     * Set by [reselecting]: the generation the caller is selecting from. The index may keep its
     * origins across the move only while the index was in step with that generation.
     */
    private var reselectFrom: Long? = null
    // Insertion-ordered so the ceiling drops the oldest entry, not an arbitrary one.
    private val origins = LinkedHashMap<String, EntryOrigin>()

    /** The generation these origins belong to. */
    val installedGeneration: Long get() = generation

    /**
     * Declares the queue that is *about to* be installed, before the engine gives it a generation.
     *
     * This exists because of an ordering fact that cost a real defect: the playback state is a
     * `StateFlow` collected on `Dispatchers.Main.immediate`, so the listening collector is resumed
     * *inside* the install, on the thread that called it. It reads the origin at that moment, and a
     * declaration made after the engine call arrives one entry too late — the first entry of the
     * queue, which is the one the listener is hearing.
     */
    fun declaring(strategyId: String, ranks: Map<String, Int> = emptyMap()) {
        declaration = Declaration(strategyId, ranks)
        // A selection that never settled is not what is being installed now.
        reselectFrom = null
    }

    /**
     * The engine call returned: [generation] when it replaced the queue, `null` when it did not
     * install anything (nothing playable) and the previous queue keeps its provenance.
     */
    fun settle(generation: Long?) {
        val pending = declaration
        declaration = null
        if (generation == null || generation == this.generation) return
        apply(generation, pending)
    }

    /**
     * Declares that the caller is *about to* select another entry of the queue it names.
     *
     * [fromGeneration] is the generation the caller is selecting from, read before the engine call.
     * The mirror of [declaring], and it exists for the same ordering fact: the engine publishes the
     * new generation while the call is still running, so the collector reads it inside the install,
     * before the caller can say whether the queue moved or was replaced. Without the declaration
     * first, that read adopted the new generation as unknown and cleared the index — one tap on an
     * entry of a radio queue left every entry of it, not only the one tapped, with no producer.
     *
     * The generation is part of the declaration because the index has to be in step with it. A queue
     * installed outside the model — the notification without an interface, a restore — never declares
     * itself, and the index keeps the generation of the queue before it: presuming the ids are the
     * same there would hand the old queue's producer to a queue nobody described.
     */
    fun reselecting(fromGeneration: Long) {
        reselectFrom = fromGeneration
        // One install at a time. A declaration left pending by one that never settled describes a
        // queue nobody installed, and the read inside this selection would have taken it as the
        // queue it is installing.
        declaration = null
    }

    /**
     * The engine call returned: [generation] when the selection moved, `null` when the command found
     * nothing to select and the queue is still the one it was.
     */
    fun settleReselection(generation: Long?) {
        val from = reselectFrom
        reselectFrom = null
        if (generation == null || generation == this.generation) return
        if (from == this.generation) this.generation = generation else apply(generation, null)
    }

    /** A queue installed outside the model: nothing known about the previous one is still true. */
    fun installed(generation: Long, strategyId: String) {
        declaration = null
        apply(generation, Declaration(strategyId, emptyMap()))
    }

    /** Declares one entry. A generation this object was not told about is adopted. */
    fun record(generation: Long, entryId: String, origin: EntryOrigin) {
        // A generation older than the one installed is a write that arrived late. Adopting it would
        // roll the index backwards — the same guard `originOf` carries, for the same reason.
        if (generation < this.generation) return
        adopt(generation)
        put(entryId, origin)
    }

    /** The origin of [entryId] in [generation], or the queue's default when nothing declared it. */
    fun originOf(generation: Long, entryId: String): EntryOrigin {
        // A generation older than the one installed is a close that arrived late: the entry it
        // belongs to was already replaced. Adopting it would roll the index backwards and clear the
        // map of the queue that is playing — which is how one delayed read used to erase the
        // provenance of every entry that came after it.
        if (generation < this.generation) return EntryOrigin.Unknown
        adopt(generation)
        return origins[entryId] ?: defaultOrigin
    }

    private fun adopt(generation: Long) {
        if (generation == this.generation) return
        val pending = declaration
        declaration = null
        val from = reselectFrom
        reselectFrom = null
        if (pending == null && from == this.generation) {
            // The selection moved inside the same queue and the read arrived before the caller could
            // say so. The ids did not change, so neither did who produced them.
            this.generation = generation
            return
        }
        apply(generation, pending)
    }

    private fun apply(generation: Long, declaration: Declaration?) {
        this.generation = generation
        reselectFrom = null
        defaultOrigin = declaration?.let { EntryOrigin(it.strategyId, -1) } ?: EntryOrigin.Unknown
        origins.clear()
        declaration?.ranks?.forEach { (entryId, rank) ->
            put(entryId, EntryOrigin(declaration.strategyId, rank))
        }
    }

    private fun put(entryId: String, origin: EntryOrigin) {
        // Re-inserting moves the entry to the end, so the ceiling evicts by last touch, not by first.
        origins.remove(entryId)
        origins[entryId] = origin
        if (origins.size > capacity) origins.remove(origins.keys.first())
    }

    companion object {
        /**
         * Entries kept before the oldest is dropped. A queue is tens of entries; the ceiling is here
         * so a long session that keeps appending and removing cannot grow the map without bound.
         */
        const val CAPACITY = 512
    }
}

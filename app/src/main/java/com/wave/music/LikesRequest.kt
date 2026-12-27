package com.wave.music

/**
 * The liked-collection request, as one state with its own transitions.
 *
 * It was three fields on the `ViewModel` — a boolean, another boolean and a counter — read and
 * written from six places, and the defects that came out of it were all the same defect: an answer
 * arriving after the question had been withdrawn. Reading the collection is a network suspension,
 * and everything decided before it can have changed by the time it returns.
 *
 * Two facts, not one: `requested` is what the person asked for, `enqueued` is whether the collection
 * actually reached the queue. Only the second says the promise was kept, and conflating them is how
 * a single like draining emptied the queue and the app concluded the whole collection had been
 * served.
 *
 * The epoch is the withdrawal: every stop bumps it, and an answer carrying an old one belongs to a
 * question nobody is asking. It is here rather than on the caller so that "did this survive" is one
 * comparison with a name, in a file that can be tested.
 */
internal class LikesRequest {
    var requested: Boolean = false
        private set

    var enqueued: Boolean = false
        private set

    private var epoch: Long = 0L

    /** The person asked for the collection. */
    fun ask() {
        requested = true
    }

    /** The epoch an answer will carry; hand it back to [isLive] when the read returns. */
    fun ticket(): Long = epoch

    /** Whether an answer carrying [ticket] still belongs to the request being made. */
    fun isLive(ticket: Long): Boolean = ticket == epoch && requested

    /** The collection is in the queue; a drained queue will mean it was served. */
    fun markEnqueued() {
        if (requested) enqueued = true
    }

    /** Asked for and not yet queued — the only state in which the collection must be read again. */
    fun needsAsking(): Boolean = requested && !enqueued

    /** Served. Only when the collection is what drained. */
    fun settle() {
        requested = false
        enqueued = false
    }

    /** Whoever takes the queue back voids every answer still in flight. */
    fun cancel() {
        epoch++
        settle()
    }
}

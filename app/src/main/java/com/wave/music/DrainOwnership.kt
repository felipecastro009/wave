package com.wave.music

/**
 * One drain. Nothing but identity: two tokens are never equal, and a token that was displaced is
 * recognisable as such for as long as the object lives.
 */
internal class DrainToken

/**
 * Who may write the drain's state — the phase, the queue and the collection request.
 *
 * The drain was written as if only one could ever exist, and `pump()` made "only one" untrue: any
 * event starts a drain, and a cancelled drain **keeps running until its next suspension point** —
 * `LikesOfflineQueue.drain()` has none. `Job.isActive` answers whether a coroutine was cancelled; it
 * does not answer who the queue belongs to, and the two questions are not the same one.
 *
 * So ownership is a token, taken once per drain and revoked synchronously by whoever wants the
 * queue back. Every write of the drain's state checks it first. A drain that lost the token is not
 * stopped — it may be inside a blocking transfer — but nothing it does reaches the state.
 */
internal class DrainOwnership {
    private var owner: DrainToken? = null

    /** Takes ownership for a new drain, displacing whoever held it. */
    @Synchronized
    fun start(): DrainToken {
        val token = DrainToken()
        owner = token
        return token
    }

    @Synchronized
    fun isOwner(token: DrainToken): Boolean = owner === token

    /**
     * Whether any drain holds the state.
     *
     * A caller that is not a drain asks this before writing: with a drain running, the phase and the
     * queue are its to decide, and a stray `WAITING_LIST` from a request path with no token hid the
     * progress bar of a batch that kept downloading.
     */
    @Synchronized
    fun hasOwner(): Boolean = owner != null

    /**
     * Gives up a token the caller still holds; returns whether it was the owner.
     *
     * Used on the normal exit of a drain. A drain that was displaced comes back `false`, which is
     * how its `finally` knows the phase belongs to someone else now.
     */
    @Synchronized
    fun release(token: DrainToken): Boolean {
        if (owner !== token) return false
        owner = null
        return true
    }

    /** Takes ownership away and returns the token that held it, or null when nobody did. */
    @Synchronized
    fun revoke(): DrainToken? {
        val previous = owner
        owner = null
        return previous
    }
}

/**
 * Runs [drain] once every job in [earlier] has finished unwinding, or after [timeoutMs] — whichever
 * comes first.
 *
 * A list and not "the previous job": the reference a caller keeps is the last one it started, and a
 * handover that only joined that job skipped the ones before it. The case that broke: drain 2 is
 * itself waiting for drain 1, both are cancelled, and "the previous" is drain 2 — already finished —
 * so drain 3 ran alongside drain 1, which was still transferring.
 *
 * The wait is not what makes the handover correct: [DrainOwnership] already refuses the old drain's
 * writes from the moment the token changes. It is what keeps two drains from working the same file,
 * and it is bounded because a drain that never finishes must not take the queue down with it. Past
 * the bound the old one is still harmless; it just is not waited for any more.
 */
internal suspend fun handOver(
    earlier: Collection<kotlinx.coroutines.Job>,
    timeoutMs: Long,
    drain: suspend () -> Unit
) {
    kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
        earlier.forEach { if (!it.isCompleted) it.join() }
    }
    drain()
}

/**
 * Every drain that has not finished yet.
 *
 * `likesOfflineJob` is only the last one started, and stopping a drain sets it to null — so a
 * handover built on that reference waited for nothing at all: the one case it existed for, a new
 * drain right after a cancel, was exactly the case where the reference was gone. This keeps them
 * until they actually finish, which is what "wait for the previous one" has to mean.
 *
 * A drain is removed by its own completion, not by the code that cancelled it: a job cancelled
 * before it ever started never runs its body, and its entry would keep every later handover waiting.
 */
internal class DrainRoster {
    private val inFlight = java.util.concurrent.CopyOnWriteArraySet<kotlinx.coroutines.Job>()

    /** The drains still to be waited for, oldest first. */
    fun earlier(): List<kotlinx.coroutines.Job> = inFlight.filter { !it.isCompleted }

    fun add(job: kotlinx.coroutines.Job) {
        inFlight += job
        job.invokeOnCompletion { inFlight -= job }
    }

    fun cancelAll() {
        inFlight.forEach { it.cancel() }
    }
}

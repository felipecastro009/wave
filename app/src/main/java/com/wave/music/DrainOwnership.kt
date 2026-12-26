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
 * Runs [drain] once [previous] has finished unwinding, or after [timeoutMs] — whichever comes first.
 *
 * The wait is not what makes the handover correct: [DrainOwnership] already refuses the old drain's
 * writes from the moment the token changes. It is what keeps two drains from working the same file,
 * and it is bounded because a drain that never finishes must not take the queue down with it. Past
 * the bound the old one is still harmless; it just is not waited for any more.
 */
internal suspend fun handOver(
    previous: kotlinx.coroutines.Job?,
    timeoutMs: Long,
    drain: suspend () -> Unit
) {
    kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { previous?.join() }
    drain()
}

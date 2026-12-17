package com.wave.music

internal enum class ProfileLoadAction { Reuse, Join, Load }

internal fun profileLoadAction(fresh: Boolean, inFlight: Boolean): ProfileLoadAction = when {
    fresh -> ProfileLoadAction.Reuse
    inFlight -> ProfileLoadAction.Join
    else -> ProfileLoadAction.Load
}

/** Short-lived premium confirmation policy; never used to grant audio rights. */
internal class ProfileFreshness(
    private val ttlMs: Long = 5L * 60L * 1_000L,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private var confirmedAtMs = 0L

    fun isFresh(): Boolean = confirmedAtMs > 0L && nowMs() - confirmedAtMs < ttlMs

    fun markConfirmed() {
        confirmedAtMs = nowMs()
    }

    fun invalidate() {
        confirmedAtMs = 0L
    }
}

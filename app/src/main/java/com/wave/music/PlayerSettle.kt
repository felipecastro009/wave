package com.wave.music

/** Fraction of the travel a slow drag must cover before the player commits to the new state. */
internal const val PlayerCloseCommitFraction = .40f
internal const val PlayerOpenCommitFraction = .24f

/** Fling speed, in travel fractions per second, that decides the state regardless of distance. */
internal const val PlayerFlingFractionVelocity = .7f

/**
 * Decides where the player settles after a drag. [progress] is 1 when fully open. A fling decides by direction
 * even over a short drag. Without speed, a player that started open stays open until it was pulled down
 * by [PlayerCloseCommitFraction], and a closed one opens once pulled up by [PlayerOpenCommitFraction].
 * A cancelled gesture returns to where it started.
 */
internal fun playerSettleTarget(progress: Float, fractionVelocity: Float, startedOpen: Boolean, cancelled: Boolean): Boolean = when {
    cancelled -> startedOpen
    fractionVelocity > PlayerFlingFractionVelocity -> true
    fractionVelocity < -PlayerFlingFractionVelocity -> false
    startedOpen -> progress > 1f - PlayerCloseCommitFraction
    else -> progress > PlayerOpenCommitFraction
}

package com.wave.music

/** The only layer allowed to paint the current track's artwork at a given player position. */
internal enum class PlayerArtworkOwner { Mini, Shared, Full }

internal fun playerArtworkOwner(progress: Float, hasMiniCover: Boolean): PlayerArtworkOwner = when {
    progress <= 0f -> PlayerArtworkOwner.Mini
    progress >= 1f -> PlayerArtworkOwner.Full
    hasMiniCover -> PlayerArtworkOwner.Shared
    else -> PlayerArtworkOwner.Full
}

/** Compact chrome clears the panel before the full player's chrome starts entering. */
internal fun playerMiniChromeAlpha(progress: Float): Float =
    (1f - progress.coerceIn(0f, 1f) / .24f).coerceIn(0f, 1f)

internal fun playerFullChromeAlpha(progress: Float): Float =
    MotionSystem.easeOut.transform(((progress.coerceIn(0f, 1f) - .52f) / .42f).coerceIn(0f, 1f))

/** A small, reversible depth cue. Reduced motion keeps the previous screen stationary. */
internal fun playerBackdropScale(progress: Float, reducedMotion: Boolean): Float =
    if (reducedMotion) 1f else 1f - .025f * progress.coerceIn(0f, 1f)

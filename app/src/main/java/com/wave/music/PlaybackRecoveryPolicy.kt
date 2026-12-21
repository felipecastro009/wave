package com.wave.music

import kotlin.math.abs

/** Result of classifying a transport failure before touching the recovery budget. */
enum class PlaybackFailureStage { Http, MediaTransport, Network, Decoder, Output, LocalPolicy, Unknown }

internal enum class RecoveryDisposition { Recover, EndOfStream, Fail }

internal const val MaxAppRecoveries = 2
internal const val RecoveryNoticeDelayMs = 350L
internal const val RecoveryStabilityAdvanceMs = 1_000L
internal const val RecoverySeekToleranceMs = 750L
internal const val RecoveryMaxRetryAfterMs = 2_000L

/**
 * HTTP and transport classification for the single app-level recovery owner.
 *
 * 400 and 416 are not blanket-retryable: a 400 is recoverable only when the failed request was a
 * range/chunk request, and a 416 is an EOF only when the requested position is at or beyond a
 * known duration. A generic 416 in the middle of a track is inconsistent and must be retried at
 * the same temporal target within the budget.
 */
internal fun recoveryDisposition(
    httpStatus: Int,
    failedWasRangeRequest: Boolean,
    resumePositionMs: Long,
    durationMs: Long,
    stage: PlaybackFailureStage = PlaybackFailureStage.MediaTransport
): RecoveryDisposition = when {
    stage == PlaybackFailureStage.Decoder || stage == PlaybackFailureStage.Output ||
        stage == PlaybackFailureStage.LocalPolicy -> RecoveryDisposition.Fail
    httpStatus == 416 -> {
        if (durationMs > 0L && resumePositionMs >= durationMs - RecoverySeekToleranceMs) {
            RecoveryDisposition.EndOfStream
        } else {
            RecoveryDisposition.Recover
        }
    }
    httpStatus == 400 -> if (failedWasRangeRequest) RecoveryDisposition.Recover else RecoveryDisposition.Fail
    httpStatus == 401 || httpStatus == 403 || httpStatus == 404 || httpStatus == 410 ||
        httpStatus == 429 || httpStatus in 500..599 ||
        (httpStatus == 0 && (stage == PlaybackFailureStage.MediaTransport || stage == PlaybackFailureStage.Network)) -> RecoveryDisposition.Recover
    else -> RecoveryDisposition.Fail
}

internal fun seekTargetReached(positionMs: Long, targetMs: Long): Boolean =
    targetMs >= 0L && abs(positionMs - targetMs) <= RecoverySeekToleranceMs

/**
 * A range/media-protocol failure (no HTTP status from the player) is the last signal to stop
 * rotating native URLs and let the final recovery attempt use NewPipe. HTTP status failures
 * keep the native client-rotation path, which can still recover with another issuing client.
 */
internal fun forceNewPipeOnFinalAttempt(
    attempt: Int,
    httpStatus: Int,
    failedOrigin: AudioStreamOrigin?,
    stage: PlaybackFailureStage = PlaybackFailureStage.MediaTransport
): Boolean = attempt >= MaxAppRecoveries && httpStatus == 0 &&
    stage == PlaybackFailureStage.MediaTransport && failedOrigin != AudioStreamOrigin.NewPipe

/**
 * At most two app-coordinated recoveries per audio incident. The budget survives recovery
 * preparation, internal READY/BUFFERING events, recovery seeks and a second failure; it is
 * renewed only by an intentional new selection/retry or by proven stable playback.
 */
internal class RecoveryBudget(private val maxAttempts: Int = MaxAppRecoveries) {
    private var sessionKey: String? = null
    private var attempts: Int = 0

    val attemptsUsed: Int
        get() = attempts
    val incidentKey: String?
        get() = sessionKey

    fun nextAttempt(sessionKey: String): Int? {
        if (this.sessionKey != sessionKey) {
            this.sessionKey = sessionKey
            attempts = 0
        }
        if (attempts >= maxAttempts) return null
        attempts++
        return attempts
    }

    fun markStable(sessionKey: String) {
        if (this.sessionKey == sessionKey) reset()
    }

    fun reset() {
        sessionKey = null
        attempts = 0
    }
}

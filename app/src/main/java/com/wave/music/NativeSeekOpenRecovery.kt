package com.wave.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * One explicit temporal intent for the shared player, never a ban on ordinary loader retries.
 * The MediaItem key identifies the particular load, not a track, signed URI or user.
 */
@OptIn(UnstableApi::class)
internal class NativeSeekOpenGate {
    internal data class Request(val mediaKey: String, val targetMs: Long)

    private val keys = AtomicLong()
    private val current = AtomicReference<Request?>()

    fun mediaKey(): String = "wave-native-seek-${keys.incrementAndGet()}"

    fun arm(mediaKey: String, targetMs: Long) {
        if (targetMs <= 0L) {
            clear(mediaKey)
        } else {
            current.set(Request(mediaKey, targetMs))
        }
    }

    fun clear(mediaKey: String?) {
        val request = current.get()
        if (request != null && request.mediaKey == mediaKey) current.compareAndSet(request, null)
    }

    fun atOpen(spec: DataSpec): Request? =
        current.get()?.takeIf { spec.position > 0L && it.mediaKey == spec.key }

    fun claim(request: Request, spec: DataSpec, mediaStartMs: Long, bytesLoaded: Long): Boolean =
        spec.key == request.mediaKey && spec.position > 0L && mediaStartMs == request.targetMs &&
            bytesLoaded == 0L && current.compareAndSet(request, null)
}

@OptIn(UnstableApi::class)
internal class NativeSeekOpenFailure(
    val request: NativeSeekOpenGate.Request,
    original: IOException
) : DataSourceException(original, causeReason(original)) {
    private companion object {
        fun causeReason(error: IOException): Int =
            generateSequence<Throwable>(error) { it.cause }.take(24)
                .filterIsInstance<DataSourceException>().firstOrNull()?.reason
                ?: PlaybackException.ERROR_CODE_IO_UNSPECIFIED
    }
}

/**
 * Media3 1.11.1 may replace the requested byte position with the previous extractor read
 * position if the first OPEN for a seek throws before the extractor is reinitialized. Only
 * hand that initial seek failure to Wave; leave reads, index probes, other items and providers
 * on Media3's existing policy. Transport receives the preserved error once through onPlayerError.
 */
@OptIn(UnstableApi::class)
internal class NativeSeekOpenErrorPolicy(private val gate: NativeSeekOpenGate) : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val failure = generateSequence<Throwable>(info.exception) { it.cause }.take(24)
            .filterIsInstance<NativeSeekOpenFailure>().firstOrNull()
        if (failure != null && gate.claim(
                failure.request, info.loadEventInfo.dataSpec, info.mediaLoadData.mediaStartTimeMs,
                info.loadEventInfo.bytesLoaded
            )
        ) {
            return C.TIME_UNSET
        }
        if (isPermanentlyUnplayable(info.exception)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(info)
    }

    private fun isPermanentlyUnplayable(error: Throwable?): Boolean {
        var cause = error
        var depth = 0
        while (cause != null && depth++ < PERMANENT_CAUSE_DEPTH) {
            if (cause is YouTubeStreamResolver.PermanentlyUnplayableException) return true
            cause = cause.cause?.takeIf { it !== cause }
        }
        return false
    }

    private companion object {
        const val PERMANENT_CAUSE_DEPTH = 8
    }
}

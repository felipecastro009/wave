package com.wave.music

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeSeekOpenErrorPolicyTest {
    private val gate = NativeSeekOpenGate()
    private val key = gate.mediaKey()
    private val policy = NativeSeekOpenErrorPolicy(gate)
    private val target = 116_000L
    private fun spec(mediaKey: String? = key, position: Long = 3_712_044L) =
        DataSpec.Builder().setUri(Uri.parse("https://fixture.invalid/media"))
            .setKey(mediaKey).setPosition(position).build()

    private fun info(data: DataSpec, mediaStart: Long, error: IOException, loaded: Long = 0L) =
        LoadErrorInfo(
            LoadEventInfo.Builder(1L, data, 100L).setBytesLoaded(loaded).build(),
            MediaLoadData(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_AUDIO, null, 0, null, mediaStart, 150_000L),
            error, 2
        )

    @Test fun transfersOnlyTheFirstNativeOpenForTheActiveExplicitSeek() {
        gate.arm(key, target)
        val sought = spec()
        val token = requireNotNull(gate.atOpen(sought))
        val original = HttpDataSource.InvalidResponseCodeException(
            429, "fixture", null, mapOf("Retry-After" to listOf("1")), sought, ByteArray(0)
        )
        val marked = NativeSeekOpenFailure(token, original)
        assertSame(original, marked.cause)
        assertEquals(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, marked.reason)
        assertEquals(1_000L, retryAfterMs(original.headerFields))
        assertEquals(1_000L, policy.getRetryDelayMsFor(info(sought, target, marked, loaded = 1)))
        assertEquals(1_000L, policy.getRetryDelayMsFor(info(sought, 0L, marked)))
        assertEquals(1_000L, policy.getRetryDelayMsFor(info(sought, target - 1L, marked)))
        assertEquals(1_000L, policy.getRetryDelayMsFor(info(sought, target, original)))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(sought, target, marked)))
        assertEquals(1_000L, policy.getRetryDelayMsFor(info(sought, target, marked)))
        assertNull(gate.atOpen(sought))
    }

    @Test fun permanentlyUnplayableDoesNotGetAnExtraMedia3Retry() {
        val error = YouTubeStreamResolver.PermanentlyUnplayableException("fixture permanent")
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(spec(), 0L, error)))
    }

    @Test fun doesNotOwnIndexZeroOldOrUnarmedLoads() {
        assertNull(gate.atOpen(spec()))
        gate.arm(key, target)
        assertNull(gate.atOpen(spec(position = 0L)))
        assertNull(gate.atOpen(spec(mediaKey = null)))
        assertNull(gate.atOpen(spec(mediaKey = gate.mediaKey())))
        val token = requireNotNull(gate.atOpen(spec()))
        val marked = NativeSeekOpenFailure(token, MediaRangeException("fixture"))
        gate.arm(key, target + 1_000L)
        assertEquals(1_000L, policy.getRetryDelayMsFor(info(spec(), target, marked)))
        gate.clear(key)
        assertNull(gate.atOpen(spec()))
    }
}

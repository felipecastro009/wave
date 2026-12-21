package com.wave.music

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

internal data class HttpTextResult(
    val code: Int,
    val text: String,
    val retryAfterMs: Long? = null
)

internal class SyncSingleDispatch {
    private val started = java.util.concurrent.atomic.AtomicBoolean()
    fun acquire(): Boolean = started.compareAndSet(false, true)
}

internal class SyncRequestLease(
    val check: () -> Unit,
    private val enqueue: (Call, Boolean, () -> Unit) -> Unit,
    val complete: (Call) -> Unit,
    val mutating: Boolean = false
) {
    fun mutation(): SyncRequestLease = SyncRequestLease(check, enqueue, complete, mutating = true)
    fun submit(call: Call, begin: () -> Unit) = enqueue(call, mutating, begin)
}

/**
 * Executes a request with a real cancellation link: cancelling the coroutine cancels the
 * OkHttp Call, which also aborts a body read in progress. The response is always closed, including
 * when it arrives after cancellation.
 */
internal suspend fun OkHttpClient.executeTextCancellable(request: Request, lease: SyncRequestLease? = null): HttpTextResult =
    suspendCancellableCoroutine { continuation ->
        val guarded = if (lease?.mutating == true) {
            request.newBuilder().tag(SyncSingleDispatch::class.java, SyncSingleDispatch()).build()
        } else request
        val call = newCall(guarded)
        continuation.invokeOnCancellation { call.cancel() }
        val callback = object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                lease?.complete?.invoke(call)
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { resp ->
                        val text = resp.body.string()
                        val retryAfter = SponsorBlockClient.retryAfterMs(resp.header("Retry-After"), System.currentTimeMillis())
                        if (continuation.isActive) continuation.resume(HttpTextResult(resp.code, text, retryAfter), null)
                    }
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                } finally {
                    lease?.complete?.invoke(call)
                }
            }
        }
        try {
            if (lease == null) call.enqueue(callback) else lease.submit(call) { call.enqueue(callback) }
        } catch (e: Exception) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }
    }

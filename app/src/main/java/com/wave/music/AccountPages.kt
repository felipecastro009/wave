package com.wave.music

import java.io.IOException
import kotlinx.serialization.json.*

internal class SyncExpired : IOException("Session expired")

internal class SyncHttpException(
    val statusCode: Int,
    val retryAfterMs: Long? = null,
    message: String
) : IOException(message)

internal suspend fun InnerTubeClient.accountPages(id: String, cookie: String, syncLease: SyncRequestLease? = null): List<JsonObject> {
    val pages = mutableListOf<JsonObject>()
    val seen = mutableSetOf<String>()
    var token: String? = null
    while (pages.size < 50) {
        val body = buildJsonObject {
            if (token == null) put("browseId", id) else put("continuation", token)
        }
        val page = post("browse", body, anonymous = false, cookieOverride = cookie, syncLease = syncLease)
        checkSyncResponse(page)
        if (page["contents"] == null && page["continuationContents"] == null &&
            page.findFirst("appendContinuationItemsAction") == null) throw IOException("Unknown page format")
        pages.add(page)
        token = accountContinuation(page) ?: return pages
        if (!seen.add(token)) throw IOException("Repeated continuation")
    }
    throw IOException("Incomplete library")
}

private fun accountContinuation(root: JsonObject): String? {
    for (key in listOf("musicPlaylistShelfRenderer", "musicShelfRenderer", "gridRenderer",
        "continuationContents", "appendContinuationItemsAction")) {
        for (scope in root.findAll(key)) {
            val token = scope.findFirst("continuationItemRenderer")?.findFirst("continuationCommand").str("token")
                ?: scope.findFirst("nextContinuationData").str("continuation")
            if (!token.isNullOrBlank()) return token
        }
    }
    return null
}

internal fun checkSyncResponse(res: JsonObject) {
    val err = res["error"] ?: res.findFirst("error")?.takeIf { it is JsonObject }
    err?.let {
        val code = it.str("code")?.toIntOrNull()
        val status = it.str("status")
        if (code == 401 || status == "UNAUTHENTICATED") throw SyncExpired()
        throw IOException("InnerTube error: ${status ?: code ?: "unknown"}")
    }
    val status = res.str("status")
    if (status == "STATUS_FAILED" || status == "FAILED" || status == "ERROR") throw IOException("InnerTube status: $status")
    if (status == "LOGIN_REQUIRED" || status == "UNAUTHENTICATED") throw SyncExpired()
    val loggedOut = res.findFirst("loggedOut")?.let { it is JsonPrimitive && it.booleanOrNull == true } == true
    if (loggedOut) throw SyncExpired()
}

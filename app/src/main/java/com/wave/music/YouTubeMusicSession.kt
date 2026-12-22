// SPDX-License-Identifier: GPL-3.0-or-later
// Session detection derived from Prism by Yigder (https://github.com/Yigder/Prism) at 38b926d082, GPL-3.0:
//   app/src/main/java/com/prism/music/ui/screens/LoginScreen.kt (checkCookies: SAPISID / __Secure-3PAPISID)
// Adapted for Wave (DEC-RAES-015/017): gated by BuildConfig.YTM_PILOT (currently enabled in release too; pending Felipe's
// distribution decision), the session lives only in an encrypted file in noBackupFilesDir.
// Cookie values are never logged, shown or written anywhere else.
package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Login flag (DEC-RAES-017): follows BuildConfig.YTM_PILOT, which the release build currently enables (pending decision).
internal var youTubeMusicLogin = BuildConfig.YTM_PILOT

private val SESSION_COOKIES = setOf("SAPISID", "__Secure-3PAPISID")

/** True when a Cookie header for music.youtube.com carries a signed-in session. Only names are inspected. */
internal fun hasYtmSession(cookieHeader: String?): Boolean =
    cookieHeader?.split(';')?.any { it.trim().substringBefore('=') in SESSION_COOKIES } == true

/** InnerTube Authorization header for a signed-in session, or null without SAPISID. */
internal fun sapisidHash(cookieHeader: String, origin: String, nowSeconds: Long): String? {
    val sapisid = cookieHeader.split(';').map(String::trim).firstNotNullOfOrNull { part ->
        part.substringAfter('=').takeIf { part.substringBefore('=') in SESSION_COOKIES && it.isNotEmpty() }
    } ?: return null
    val digest = MessageDigest.getInstance("SHA-1").digest("$nowSeconds $sapisid $origin".toByteArray())
    return "SAPISIDHASH ${nowSeconds}_" + digest.joinToString("") { "%02x".format(it) }
}

private val LOGOUT_HTTP = okhttp3.OkHttpClient.Builder()
    .waveNetwork("youtube")
    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
    .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
    .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .qaAudit()
    .build()

/**
 * Asks YouTube to end the session behind [cookieHeader]. The stored header only carries youtube.com cookies, so it is
 * sent to that host alone and redirects are never followed (no cookie reaches another host). Blocking; failures ignored.
 */
internal fun requestServerLogout(cookieHeader: String) {
    runCatching {
        val request = okhttp3.Request.Builder()
            .url("https://www.youtube.com/logout")
            .header("Cookie", cookieHeader)
            .build()
        LOGOUT_HTTP.newCall(request).execute().close()
    }
}

/** Where the session cookie is kept; the app uses [KeystoreSessionStore], JVM tests use a fake. */
interface SessionStore {
    fun read(): String?
    fun write(cookie: String)
    fun clear()

    /** Non-secret, opaque cache scope for the current session. Not the cookie. */
    fun readScope(): String? = null
    fun writeScope(scope: String) {}
    fun clearScope() {}

    // Test stores may use their in-memory pair. Production overrides both methods with one encrypted record.
    fun readOwned(): StoredYtmSession? = read()?.let { StoredYtmSession(it, readScope(), true) }
    fun writeOwned(cookie: String, scope: String) {
        writeScope(scope)
        write(cookie)
    }
}

/** Never use a data class: diagnostic toString must not contain a credential. */
class StoredYtmSession(val cookie: String, val scope: String?, internal val scoped: Boolean)
internal class SyncSessionGrant(val accountScope: String, internal val cookie: String)
internal class SyncAuthorizationChanged : IOException("Sync authorization changed")


/** Holds the YouTube Music session; [cookie] is null on the anonymous path (the default). */
class YouTubeMusicSession(
    private val store: SessionStore,
    private val clearWebCookies: () -> Unit = {},
    private val serverLogout: (String) -> Unit = ::requestServerLogout,
    private val newScope: () -> String = {
        java.util.UUID.randomUUID().toString().replace("-", "")
    },
    deferLoad: Boolean = false
) {
    private val lock = Any()
    @Volatile private var loaded = false
    @Volatile private var cached: String? = null
    private var grant: SyncSessionGrant? = null
    private val _syncAuthorized = MutableStateFlow(false)
    internal val syncAuthorized = _syncAuthorized.asStateFlow()
    private val activeSyncCalls = mutableSetOf<okhttp3.Call>()

    internal fun syncAuthorization(): SyncSessionGrant? = synchronized(lock) { grant }

    internal fun dispatchSync(
        expected: SyncSessionGrant,
        call: okhttp3.Call,
        enqueue: () -> Unit
    ) = synchronized(lock) {
        if (grant !== expected) throw SyncAuthorizationChanged()
        activeSyncCalls.add(call)
        try {
            enqueue()
        } catch (e: Exception) {
            activeSyncCalls.remove(call)
            throw e
        }
    }

    internal fun completeSync(call: okhttp3.Call) {
        synchronized(lock) { activeSyncCalls.remove(call) }
    }

    private fun revokeSync() {
        grant = null
        _syncAuthorized.value = false
        val calls = activeSyncCalls.toList()
        activeSyncCalls.clear()
        calls.forEach { it.cancel() }
    }
    private val _signedIn = MutableStateFlow(false)
    val signedIn = _signedIn.asStateFlow()

    // Cache ownership follows a session, not the cookie bytes. A random scope survives a restart
    // while the same session is stored; sign-in and sign-out rotate it before remote UI reads it.
    private val _cacheScope = MutableStateFlow(ANONYMOUS_CACHE_SCOPE)
    val cacheScopeFlow: StateFlow<String> = _cacheScope.asStateFlow()
    val cacheScope: String get() = _cacheScope.value

    init {
        if (!deferLoad) hydrateFromStore()
    }

    /** Called before the scope flow changes, so owners can clear remote state before UI observes it. */
    @Volatile
    var onScopeChanged: (() -> Unit)? = null

    // Called under the same lock as sign-in/out, including when startup is deferred to IO.
    private fun hydrateFromStore() = synchronized(lock) {
        if (loaded) return@synchronized
        val stored = runCatching { store.readOwned() }.getOrNull()?.takeIf { hasYtmSession(it.cookie) }
        val scope = stored?.scope?.takeIf { it.isNotBlank() && it != ANONYMOUS_CACHE_SCOPE }
            ?: if (stored == null) ANONYMOUS_CACHE_SCOPE else newScope()
        if (stored?.scoped == true && stored.scope == null) runCatching { store.writeOwned(stored.cookie, scope) }
        publishSession(stored?.cookie, scope, owned = stored?.scoped == true)
    }

    private fun publishSession(cookie: String?, scope: String, owned: Boolean) {
        cached = cookie
        grant = if (cookie != null && owned && scope != ANONYMOUS_CACHE_SCOPE) SyncSessionGrant(scope, cookie) else null
        _syncAuthorized.value = grant != null
        _signedIn.value = cookie != null
        _cacheScope.value = scope
        loaded = true
    }

    /** Deferred startup reads the encrypted store off the main thread. */
    suspend fun loadDeferred() {
        if (!loaded) withContext(Dispatchers.IO) { hydrateFromStore() }
    }

    fun cookie(): String? = cached

    /** Keeps [cookieHeader] only when it is a signed-in session; returns whether it was kept. */
    fun signIn(cookieHeader: String?): Boolean = synchronized(lock) {
        if (cookieHeader == null || !hasYtmSession(cookieHeader)) return@synchronized false
        val scope = newScope()
        if (runCatching { store.writeOwned(cookieHeader, scope) }.isFailure) return@synchronized false
        revokeSync()
        cached = null
        onScopeChanged?.invoke()
        publishSession(cookieHeader, scope, owned = true)
        true
    }

    /** Revokes local authorization before account owners are notified. */
    fun signOut() {
        val prior = synchronized(lock) {
            val cookie = cached
            revokeSync()
            cached = null
            runCatching { store.clear() }
            runCatching { store.clearScope() }
            onScopeChanged?.invoke()
            publishSession(null, ANONYMOUS_CACHE_SCOPE, owned = false)
            cookie
        }
        clearWebCookies()
        prior?.let { cookie -> Thread { runCatching { serverLogout(cookie) } }.apply { isDaemon = true }.start() }
    }

    private companion object {
        const val ANONYMOUS_CACHE_SCOPE = "anonymous"
    }
}

// UI and WorkManager run in the same app process; neither can keep an independently
// hydrated sync lease alive after the other has changed the account.
internal object WaveYtmSessions {
    private var active: YouTubeMusicSession? = null

    @Synchronized
    fun get(dir: File): YouTubeMusicSession = active ?: YouTubeMusicSession(
        KeystoreSessionStore(dir), ::clearWebSession, deferLoad = true
    ).also { active = it }
}

/**
 * AES-GCM with a non-exportable Android Keystore key. The file lives in noBackupFilesDir, which Android excludes
 * from cloud backup and from device-to-device transfer.
 */
class KeystoreSessionStore(dir: File) : SessionStore {
    private val file = File(dir, "ytm-session.bin")
    private val scopeFile = File(dir, "ytm-cache-scope")

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            ALIAS, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        ).setKeySize(256)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    private val atomic = android.util.AtomicFile(file)
    @Synchronized
    private fun readRecord(): String? {
        if (!file.exists() && !File(file.path + ".bak").exists()) return null
        return runCatching {
            val bytes = atomic.readFully()
            if (bytes.size <= IV + GCM_TAG_BYTES) {
                atomic.delete()
                return null
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
            val clear = cipher.doFinal(bytes, IV, bytes.size - IV)
            try {
                String(clear)
            } finally {
                clear.fill(0)
            }
        }.getOrElse {
            atomic.delete()
            null
        }
    }

    @Synchronized
    override fun read(): String? = readOwned()?.cookie

    @Synchronized
    override fun readOwned(): StoredYtmSession? {
        val plaintext = readRecord() ?: return null
        if (!plaintext.startsWith(OWNED_PREFIX)) {
            // Legacy stored cookies remain usable for read/playback. Their former sidecar
            // cannot prove an atomic owner, so no legacy outbox can dispatch from this lease.
            return StoredYtmSession(plaintext, readScope(), false)
        }
        val body = plaintext.removePrefix(OWNED_PREFIX)
        val scope = body.substringBefore('\n')
        val cookie = body.substringAfter('\n', "")
        return StoredYtmSession(cookie, scope, true).takeIf {
            scope.isNotBlank() && scope != "anonymous" && hasYtmSession(cookie)
        }
    }

    @Synchronized
    override fun write(cookie: String) = writeRecord(cookie)

    @Synchronized
    override fun writeOwned(cookie: String, scope: String) {
        require(scope.isNotBlank() && '\n' !in scope && scope != "anonymous")
        writeRecord(OWNED_PREFIX + scope + "\n" + cookie)
    }

    private fun writeRecord(record: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val raw = record.toByteArray()
        val payload = try {
            cipher.iv + cipher.doFinal(raw)
        } finally {
            raw.fill(0)
        }
        val output = atomic.startWrite()
        try {
            output.write(payload)
            atomic.finishWrite(output)
        } catch (e: Exception) {
            atomic.failWrite(output)
            throw e
        }
        if (readRecord() != record) throw IOException("Session write not confirmed")
    }

    @Synchronized
    override fun clear() {
        atomic.delete()
    }

    @Synchronized
    override fun readScope(): String? = runCatching {
        scopeFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    @Synchronized
    override fun writeScope(scope: String) {
        runCatching { scopeFile.writeText(scope) }
    }

    @Synchronized
    override fun clearScope() {
        scopeFile.delete()
    }

    private companion object {
        const val OWNED_PREFIX = "wave-owned-v2\n"
        const val ALIAS = "wave-ytm-session"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
        const val GCM_TAG_BYTES = 16
    }
}

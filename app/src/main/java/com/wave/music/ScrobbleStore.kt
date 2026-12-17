package com.wave.music

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Credentials for optional external listening services. Never persisted in plaintext. */
internal data class ScrobbleSecrets(
    val listenBrainzToken: String = "",
    val lastFmApiKey: String = "",
    val lastFmSharedSecret: String = "",
    val lastFmSessionKey: String = ""
) {
    val hasListenBrainz: Boolean get() = listenBrainzToken.isNotBlank()
    val hasLastFm: Boolean get() = lastFmApiKey.isNotBlank() && lastFmSharedSecret.isNotBlank() && lastFmSessionKey.isNotBlank()
}

/** AES-GCM encrypted store for the optional ListenBrainz/Last.fm credentials. */
internal class ScrobbleSecretsStore(dir: File) {
    private val file = File(dir, "scrobble-secrets.bin")

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    @Synchronized
    fun read(): ScrobbleSecrets? {
        if (!file.exists()) return null
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size <= IV + TAG_BYTES) {
                file.delete()
                return null
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
            val clear = cipher.doFinal(bytes, IV, bytes.size - IV)
            try {
                val obj = JSONObject(String(clear))
                ScrobbleSecrets(
                    listenBrainzToken = obj.optString("listenBrainzToken", ""),
                    lastFmApiKey = obj.optString("lastFmApiKey", ""),
                    lastFmSharedSecret = obj.optString("lastFmSharedSecret", ""),
                    lastFmSessionKey = obj.optString("lastFmSessionKey", "")
                )
            } finally {
                clear.fill(0)
            }
        }.getOrElse {
            file.delete()
            null
        }
    }

    @Synchronized
    fun write(secrets: ScrobbleSecrets): Boolean = runCatching {
        val clean = secrets.copy(
            listenBrainzToken = secrets.listenBrainzToken.trim(),
            lastFmApiKey = secrets.lastFmApiKey.trim(),
            lastFmSharedSecret = secrets.lastFmSharedSecret.trim(),
            lastFmSessionKey = secrets.lastFmSessionKey.trim()
        )
        if (listOf(clean.listenBrainzToken, clean.lastFmApiKey, clean.lastFmSharedSecret, clean.lastFmSessionKey)
                .any { !SAFE_VALUE.matches(it) }
        ) {
            false
        } else {
            val json = JSONObject()
                .put("listenBrainzToken", clean.listenBrainzToken)
                .put("lastFmApiKey", clean.lastFmApiKey)
                .put("lastFmSharedSecret", clean.lastFmSharedSecret)
                .put("lastFmSessionKey", clean.lastFmSessionKey)
                .toString()
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val raw = json.toByteArray()
            val payload = try {
                cipher.iv + cipher.doFinal(raw)
            } finally {
                raw.fill(0)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            try {
                tmp.writeBytes(payload)
                if (!tmp.renameTo(file)) file.writeBytes(payload)
            } finally {
                tmp.delete()
            }
            true
        }
    }.getOrDefault(false)

    @Synchronized
    fun clear() {
        file.delete()
    }

    private companion object {
        const val ALIAS = "wave-scrobble-secrets"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
        const val TAG_BYTES = 16
        val SAFE_VALUE = Regex("^[\\x21-\\x7E]{0,256}$")
    }
}

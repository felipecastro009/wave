package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The player cipher config is fetched from a third-party GitHub file and drives `signatureTimestamp`,
 * the signature expression and the `nClass` obfuscation name used to build stream URLs. Nobody signs
 * that file, so the app decides for itself what it is willing to execute.
 *
 * The parser inside InnerTubeX is deliberately lenient — it walks the JSON and keeps whatever it can
 * read. This guard is the strict counterpart the app owns: it validates the parsed shape against the
 * grammar a legitimate entry can actually have, so a hostile file cannot smuggle in an arbitrary
 * signature expression, an arbitrary class name or an unbounded payload.
 *
 * There is no player-URL field in this format to canonicalise: an entry is a hash key plus
 * `{ sig, nClass, sts, aliases }`, and the URL is derived by the library from `sts`. Player URLs that
 * the library does build are already restricted to `youtube.com` hosts inside `YouTubeCipherService`.
 */
internal object PlayerConfigGuard {
    /** Mirrors `RemotePlayerConfigParser.SUPPORTED_SCHEMA_VERSION`; a bump needs a new pin and a revisit here. */
    private const val SUPPORTED_SCHEMA_VERSION = 1
    /** The live file is ~75 KB. Anything past this is not a config we want in shared preferences. */
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_PLAYERS = 4096
    private const val MAX_ALIASES = 32

    private val SIG = Regex("""^[A-Za-z0-9${'$'}_]{1,8}\(\d+,\d+,INPUT\)$""")
    private val N_CLASS = Regex("""^[A-Za-z0-9${'$'}_]{1,8}$""")
    private val PLAYER_HASH = Regex("^[a-f0-9]{8}$")

    private val ROOT_KEYS = setOf("schemaVersion", "players")
    private val ENTRY_KEYS = setOf("sig", "nClass", "sts", "aliases")

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    @Volatile private var lastChecked: String? = null
    @Volatile private var lastVerdict: Boolean = false

    /**
     * True when [raw] is a config we are willing to cache and execute. Blank is not a config; callers
     * treat that case themselves so clearing the cache keeps working.
     */
    fun accepts(raw: String): Boolean {
        if (raw == lastChecked) return lastVerdict
        val verdict = runCatching { validate(raw) }.getOrDefault(false)
        lastChecked = raw
        lastVerdict = verdict
        return verdict
    }

    private fun validate(raw: String): Boolean {
        if (raw.isBlank() || raw.length > MAX_BYTES) return false
        val root = json.parseToJsonElement(raw) as? JsonObject ?: return false
        if (root.keys != ROOT_KEYS) return false
        val schemaVersion = (root["schemaVersion"] as? JsonPrimitive)?.intValue()
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION) return false
        val players = root["players"] as? JsonObject ?: return false
        if (players.isEmpty() || players.size > MAX_PLAYERS) return false
        return players.all { (hash, entry) -> isAcceptableEntry(hash, entry) }
    }

    private fun isAcceptableEntry(hash: String, entry: kotlinx.serialization.json.JsonElement): Boolean {
        if (!PLAYER_HASH.matches(hash)) return false
        val fields = entry as? JsonObject ?: return false
        // A missing optional key is fine; an unknown one is not, so the shape cannot drift.
        if (!ENTRY_KEYS.containsAll(fields.keys)) return false

        val sig = (fields["sig"] as? JsonPrimitive)?.stringOrNull() ?: return false
        if (!SIG.matches(sig)) return false
        val nClass = (fields["nClass"] as? JsonPrimitive)?.stringOrNull() ?: return false
        if (!N_CLASS.matches(nClass)) return false
        val sts = (fields["sts"] as? JsonPrimitive)?.intValue() ?: return false
        if (sts <= 0) return false

        val aliases = fields["aliases"] ?: return true
        val list = aliases as? JsonArray ?: return false
        if (list.size > MAX_ALIASES) return false
        return list.all { item ->
            val value = (item as? JsonPrimitive)?.stringOrNull() ?: return@all false
            PLAYER_HASH.matches(value)
        }
    }

    /** `content` is the raw JSON primitive text; it must be a quoted string, never a number or boolean. */
    private fun JsonPrimitive.stringOrNull(): String? =
        if (isString) content else null

    /** An int must be a JSON number: `"1"` is not the same value as `1` for a schema field. */
    private fun JsonPrimitive.intValue(): Int? =
        if (isString) null else intOrNull
}

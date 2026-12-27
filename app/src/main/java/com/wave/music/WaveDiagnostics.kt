package com.wave.music

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The diagnostic trail a phone can actually hand over.
 *
 * Download failures were announced in the changelog as something the released build records, and it
 * did not: `debugLog` needs `DEBUG` or `DIAG_LOG`, the published release compiles both off, and even
 * with them on the lines only reach logcat — which nobody without a cable can read.
 *
 * This keeps the same lines in a bounded ring, adds the crash that ends the run, and writes them to a
 * file the person can share.
 *
 * **The redaction is part of the contract, not a nicety.** Everything that reaches the ring passes
 * through [redact] first: third-party messages from OkHttp, Media3 and the WebView's JavaScript
 * arrive here verbatim and routinely carry a signed URL with its query string. Logcat still gets the
 * raw line — it never leaves the device — but the shareable file never does.
 */
internal object WaveDiagnostics {
    /** Enough for a whole liked collection and the crash after it; small enough to be a fixed cost. */
    private const val MAX_LINES = 2000
    private const val EXPORT_FILE = "diagnostico.txt"
    /** The crash trail only: no header, so restoring it cannot re-ingest a header on every run. */
    private const val CRASH_FILE = "crash.txt"
    private const val MAX_LINE_CHARS = 300

    private val lines = ArrayDeque<String>()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private val urlPattern = Regex("""https?://\S+""")
    /** IPv4 and IPv4:port — a socket error prints the peer address verbatim. */
    private val ipv4Pattern = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}(?::\d{1,5})?\b""")
    /** A bracketed IPv6 literal, the form both a URL and a socket message carry. */
    private val ipv6Pattern = Regex("""\[[0-9A-Fa-f:]{2,}\]""")
    /**
     * A run that could be an IPv6 literal — hex digits, colons, and the dots of an IPv4 tail.
     *
     * This only narrows the candidates; [isIpv6Literal] decides. The lookahead requires two colons in
     * the run, which is what keeps dotted names and bare IPv4 out of this pass: an address and a
     * version number are the same characters, and only the colons tell them apart.
     */
    private val ipv6CandidatePattern = Regex(
        """(?<![0-9A-Fa-f:.])(?=[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*:)[0-9A-Fa-f:.]{4,}(?![0-9A-Fa-f:.])"""
    )
    /**
     * `HSID=…`, `SAPISID=…`, `visitor_data=…`: a value that identifies the session by itself.
     *
     * The prefix is part of the name. Google scopes its session cookies with `__Secure-` and
     * `__Host-` and numbers them (`__Secure-3PSID`, `__Secure-1PSIDTS`, `__Secure-3PAPISID`),
     * and a rule anchored at the bare name missed every one of them — the very cookies the WebView
     * login leaves behind.
     */
    private val cookiePattern = Regex(
        """(?i)\b(?:__secure-|__host-)?(?:\d?p)?""" +
            """(?:hsid|ssid|apisid|sapisid|sidts|sid|psid|lsid|consent|visitor_data|visitor_id|gaps)""" +
            """\s*[=:]\s*[A-Za-z0-9_\-./+%=]{6,}"""
    )
    /** An authorization header, which is a token by definition. */
    private val bearerPattern = Regex("""(?i)\bbearer\s+\S+""")
    /**
     * A JWT: three base64url segments, the first one the encoded header.
     *
     * The header is JSON, so a JWT always begins with `{"` and therefore with `ey`. Requiring that
     * prefix is the whole difference between a rule that protects the log and one that chews it: at
     * `[A-Za-z0-9_-]{8,}` per segment, `SomeClass.someMethod.someOtherName` in a stack trace is
     * three segments of eight and was replaced by `<token>`, leaving a frame nobody could read.
     */
    private val jwtPattern = Regex(
        """(?<![A-Za-z0-9_-])ey[A-Za-z0-9_-]{6,}(?:\.[A-Za-z0-9_-]{1,})+"""
    )
    /**
     * A long random-looking run — a signature, a media id, a base64 blob.
     *
     * The threshold is what keeps this from eating the log it is meant to protect. At 24 characters
     * it replaced `ERROR_CODE_IO_BAD_HTTP_STATUS` and every frame name in a stack trace, so the
     * trail that was supposed to explain a failure explained nothing. At 40 it went the other way
     * and let a whole band of real material through: an MD5 digest is 32, a SHA-1 40, and a 24-byte
     * base64 key 32. Two things make 32 safe where it looks close to the old limit — a class or
     * method name that long is rare, and a fully qualified one is split by its own dots and `$`
     * before this rule ever sees it, so each piece is far below the threshold.
     */
    private val longTokenPattern = Regex("""[A-Za-z0-9_\-]{32,}""")
    /**
     * An eleven-character YouTube id: mixed case and at least one digit.
     *
     * Plain `\w{11}` would take `MainActivity` and every similar name with it. A media id is the
     * only eleven-character run in this log that mixes all three, and a third-party message quoting
     * one is exactly the case the contract has to cover.
     */
    private val mediaIdPattern = Regex(
        """\b(?=[A-Za-z0-9_-]{11}\b)(?=[A-Za-z0-9_-]*[A-Z])(?=[A-Za-z0-9_-]*[a-z])""" +
            """(?=[A-Za-z0-9_-]*\d)[A-Za-z0-9_-]{11}\b"""
    )

    val enabled: Boolean get() = BuildConfig.DEBUG || BuildConfig.DIAG_LOG

    /**
     * The only way into the ring. Everything the contract names — URL, IP, cookie, token, raw media
     * id — is replaced, and everything else is left readable, because a trail nobody can read is the
     * same as no trail.
     */
    internal fun redact(text: String): String {
        var out = urlPattern.replace(text, "<url>")
        out = bearerPattern.replace(out, "Bearer <token>")
        out = cookiePattern.replace(out, "<cookie>")
        out = jwtPattern.replace(out, "<token>")
        out = longTokenPattern.replace(out, "<token>")
        out = mediaIdPattern.replace(out, "<token>")
        // The literal first, and the tail after: redacting `192.0.2.1` inside a mixed address left
        // the six groups in front of it followed by a colon, which the group count then rejected —
        // and the whole prefix reached the export.
        out = ipv6CandidatePattern.replace(out) { match ->
            val candidate = match.value
            if (!isIpv6Literal(candidate)) {
                candidate
            } else {
                // The colon that belongs to the sentence is given back: `host:` and `…: falhou` keep
                // their punctuation, which the match swallowed along with the address.
                val core = trimIpv6Punctuation(candidate)
                val lead = if (candidate.startsWith(core)) "" else ":"
                val trail = if (candidate.endsWith(core)) "" else ":"
                lead + "<ip>" + trail
            }
        }
        out = ipv4Pattern.replace(out, "<ip>")
        out = ipv6Pattern.replace(out, "<ip>")
        return out.take(MAX_LINE_CHARS)
    }

    /**
     * Whether a candidate run is an IPv6 literal, and not the clock, a C++ scope or a hex word.
     *
     * An IPv6 group is sixteen bits, so no group is longer than four digits. Without compression a
     * literal has exactly eight of them — that number is the whole test, and it is what tells
     * `2001:db8:0:0:0:0:0:1` from the ring's own `14:53:04`, which has four groups of two. With
     * compression it takes at least three hex digits, which keeps `a::b` and `::1` out. A trailing
     * IPv4 address is legal and counts as the last two groups — `::ffff:192.0.2.1` is the form a
     * dual-stack socket prints.
     *
     * Two conditions come from the log rather than from the address: a single colon at either end is
     * the sentence's punctuation (`host:…`, `…: connection refused`) and is dropped before the count,
     * while two colons are compression and are kept.
     *
     * **The previous rule accepted four groups without compression**, and that number was the defect:
     * it let the clock through as an address (`time:14:53:04` came out `tim<ip>`) while rejecting
     * every uncompressed address that had a label or a punctuation mark beside it — the leak the
     * greedy candidate was supposed to close. Counting eight groups closes both. What is deliberately
     * still not covered is a zone (`fe80::1%eth0`), whose suffix names an interface and not a host.
     */
    private fun isIpv6Literal(candidate: String): Boolean {
        val core = trimIpv6Punctuation(candidate)
        if (core.isEmpty()) return false

        val parts = core.split(':').toMutableList()
        var embedded = 0
        parts.lastOrNull()?.takeIf { '.' in it }?.let { tail ->
            if (!isIpv4Tail(tail)) return false
            parts.removeAt(parts.lastIndex)
            embedded = 2
        }
        if (parts.any { it.length > 4 }) return false

        val compressed = core.contains("::")
        if (compressed) {
            // `::` exactly once, and never a third colon beyond it.
            if (core.split("::").size != 2) return false
        } else if (parts.any { it.isEmpty() }) {
            return false
        }
        val groups = parts.count { it.isNotEmpty() } + embedded + if (compressed) 2 else 0
        if (groups > 8) return false
        val hex = core.count { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        return if (compressed) hex >= 3 else groups == 8
    }

    /** The candidate without the punctuation colon at either end; compression keeps its colons. */
    private fun trimIpv6Punctuation(candidate: String): String {
        var core = candidate
        if (!core.startsWith("::")) core = core.removePrefix(":")
        if (!core.endsWith("::")) core = core.removeSuffix(":")
        return core
    }

    /** The dotted tail of a mixed literal, which has to be four octets to be an address. */
    private fun isIpv4Tail(text: String): Boolean {
        val octets = text.split('.')
        if (octets.size != 4) return false
        return octets.all { octet ->
            octet.isNotEmpty() && octet.length <= 3 && octet.all(Char::isDigit) && octet.toInt() <= 255
        }
    }

    @Synchronized
    fun record(message: String) {
        if (!enabled) return
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast("${stamp.format(Date())} ${redact(message)}")
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    /**
     * Records the crash that is about to kill the run, writes it out, then lets the default handler
     * do its job.
     *
     * The write is synchronous and happens before delegating: the ring lives in memory and dies with
     * the process, so recording a crash without persisting it produced a file with everything except
     * the reason the run ended.
     */
    fun installCrashHandler(context: Context, previous: Thread.UncaughtExceptionHandler?) {
        if (!enabled) return
        val app = context.applicationContext
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                record("crash thread=${thread.name} ${error.javaClass.name}: ${error.message}")
                error.stackTrace.take(40).forEach { frame -> record("  at $frame") }
                persistCrashTrail(crashFileFor(app))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * Merges the crash that is ending this run into the file.
     *
     * Under the same lock [restoreFromDisk] holds while it reads and deletes: the restore runs on its
     * own thread from `onCreate`, and a run that dies during start-up used to have two threads on one
     * file — the handler writing what it had just seen while the restore deleted the file under it,
     * or the other way round.
     */
    @Synchronized
    private fun persistCrashTrail(file: File) {
        // Read under the same lock that guards the file. Taking the snapshot at the call site let
        // the lock go in between: the restore thread could read and delete the file in that window,
        // and this write then saw no earlier trail and overwrote it with this run's alone — losing
        // the crash the restore had just taken off disk.
        val current = lines.toList()
        // The earlier crash may not have reached the ring yet — restoring runs on its own thread
        // from `onCreate`. Reading it here, with the process already dying, is the last chance to
        // keep both, and writing the ring alone threw the earlier one away.
        val earlier = runCatching { if (file.isFile) file.readLines() else emptyList() }
            .getOrDefault(emptyList())
            // Written by a previous run, under whatever rule existed then. Re-exporting it as it
            // lies is how an address the current rule hides still leaves the device.
            .map(::redact)
        val alreadyRestored = earlier.isNotEmpty() && run {
            val seen = earlier.toHashSet()
            current.any { it in seen }
        }
        val trail = if (earlier.isEmpty() || alreadyRestored) current else earlier + current
        file.writeText(trail.takeLast(MAX_LINES).joinToString("\n"))
    }

    /**
     * Brings the previous run's crash trail back into the ring. A hang or a kill that never reached
     * the handler leaves its file behind, and starting empty would throw away the only record of it.
     * Reads off the main thread: this runs from `Application.onCreate`.
     */
    fun restoreFromDisk(context: Context) {
        if (!enabled) return
        val app = context.applicationContext
        Thread {
            runCatching {
                val file = crashFileFor(app)
                synchronized(this) {
                    if (!file.isFile) return@synchronized
                    val previous = runCatching { file.readLines().takeLast(MAX_LINES) }
                        .getOrDefault(emptyList())
                        // Whatever rule wrote it, the current one decides what leaves the device.
                        .map(::redact)
                    // Consumed under the same lock that reads it: the crash handler writes this file
                    // from another thread while the process dies, and a delete racing that write
                    // either threw away the crash it had just written or left the old one behind.
                    // Kept, it came back on every later run, describing a week-old crash as current.
                    file.delete()
                    if (previous.isEmpty()) return@synchronized
                    // The crash happened before anything already in the ring, so the restored
                    // trail goes in front and the ring stays chronological. Prepending replaced an
                    // `isEmpty` guard that assumed this read finished before any `record` — with
                    // the read on its own thread, one start-up line was enough to make it false and
                    // drop the whole crash.
                    val merged = restoredTrail(previous, lines.toList(), MAX_LINES)
                    lines.clear()
                    lines.addAll(merged)
                }
            }
        }.apply {
            name = "wave-diagnostics-restore"
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    private fun crashFileFor(context: Context): File =
        File(File(context.cacheDir, "diagnostics").apply { mkdirs() }, CRASH_FILE)

    /**
     * Writes the trail to the file the share sheet hands over, then opens the chooser.
     *
     * The file write is what belongs off the main thread. Starting the chooser does not: an
     * `Activity` asks its window manager to do that, and a call from an IO thread either throws or is
     * dropped — with the caller's `runCatching` around it, the button then did nothing at all with no
     * trace. Returns whether the sheet was actually opened.
     */
    suspend fun share(context: Context): Boolean {
        val file = withContext(Dispatchers.IO) { runCatching { writeTo(context) }.getOrNull() }
            ?: return false
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return false
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Wave · diagnóstico")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, null)
        // Only an application context needs the flag; set on an Activity it would start the chooser
        // in a task of its own, behind the app the person is looking at.
        if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return withContext(Dispatchers.Main.immediate) {
            runCatching { context.startActivity(chooser) }
                .onFailure { android.util.Log.w("WaveAudio", "share failed ${it.javaClass.simpleName}") }
                .isSuccess
        }
    }

    internal fun writeTo(context: Context): File {
        val file = File(File(context.cacheDir, "diagnostics").apply { mkdirs() }, EXPORT_FILE)
        val trail = snapshot()
        val header = buildString {
            appendLine("Wave ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            appendLine("linhas: ${trail.size}")
            appendLine()
        }
        file.writeText(header + trail.joinToString("\n"))
        return file
    }
}

/**
 * The ring after a restored trail is put in front of it, capped at [maxLines].
 *
 * The ring is chronological, so a restored crash is *older* than everything this run has recorded,
 * and the cap therefore drops from the front. The eviction used to come from the back, which threw
 * away the newest lines — this run's, the ones the restore exists to protect — and left the ring
 * describing a crash from a week ago as if nothing had happened since. It is a function of its
 * arguments so the rule can be tested without a ring, a thread or a file.
 */
internal fun restoredTrail(previous: List<String>, current: List<String>, maxLines: Int): List<String> =
    (previous + current).takeLast(maxLines)

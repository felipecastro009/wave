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
    /** `HSID=…`, `SAPISID=…`, `visitor_data=…`: a value that identifies the session by itself. */
    private val cookiePattern = Regex(
        """(?i)\b(?:hsid|ssid|apisid|sapisid|sid|psid|lsid|sidts|consent|visitor_data|visitor_id)""" +
            """\s*[=:]\s*[A-Za-z0-9_\-./+%=]{6,}"""
    )
    /** An authorization header, which is a token by definition. */
    private val bearerPattern = Regex("""(?i)\bbearer\s+\S+""")
    /** A JWT: three base64url segments. */
    private val jwtPattern = Regex("""[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""")
    /**
     * A long random-looking run — a signature, a media id, a base64 blob.
     *
     * The threshold is what keeps this from eating the log it is meant to protect. At 24 characters
     * it replaced `ERROR_CODE_IO_BAD_HTTP_STATUS`, `IllegalArgumentException` and every frame name in
     * a stack trace, so the trail that was supposed to explain a failure explained nothing. Nothing
     * an exception prints is that long and also random: class and method names stop well below it.
     */
    private val longTokenPattern = Regex("""[A-Za-z0-9_\-]{40,}""")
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
        out = ipv4Pattern.replace(out, "<ip>")
        out = ipv6Pattern.replace(out, "<ip>")
        return out.take(MAX_LINE_CHARS)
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
                val file = crashFileFor(app)
                // The earlier crash may not have reached the ring yet — restoring runs on its own
                // thread from `onCreate`. Reading it here, with the process already dying, is the
                // last chance to keep both, and writing the ring alone threw the earlier one away.
                val earlier = runCatching { if (file.isFile) file.readLines() else emptyList() }
                    .getOrDefault(emptyList())
                val current = snapshot()
                val alreadyRestored = earlier.isNotEmpty() && run {
                    val seen = earlier.toHashSet()
                    current.any { it in seen }
                }
                val trail = if (earlier.isEmpty() || alreadyRestored) current else earlier + current
                file.writeText(trail.takeLast(MAX_LINES).joinToString("\n"))
            }
            previous?.uncaughtException(thread, error)
        }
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
                if (!file.isFile) return@runCatching
                val previous = file.readLines().takeLast(MAX_LINES)
                // Consumed. Kept, it came back on every later run, describing a crash from a week
                // ago as if it had just happened.
                file.delete()
                if (previous.isEmpty()) return@runCatching
                synchronized(this) {
                    // The crash happened before anything already in the ring, so it goes in front.
                    // Prepending replaced an `isEmpty` guard that assumed this read finished before
                    // any `record` — with the read on its own thread, one start-up line was enough
                    // to make it false and drop the whole crash.
                    previous.asReversed().forEach(lines::addFirst)
                    while (lines.size > MAX_LINES) lines.removeLast()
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

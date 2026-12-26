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
    private val longTokenPattern = Regex("""[A-Za-z0-9_\-]{24,}""")

    val enabled: Boolean get() = BuildConfig.DEBUG || BuildConfig.DIAG_LOG

    /**
     * The only way into the ring. A URL becomes `<url>` and anything token-shaped becomes `<token>`:
     * an exception message from a network library is the most likely place for a signed media URL to
     * appear, and it appears there in full.
     */
    internal fun redact(text: String): String {
        val withoutUrls = urlPattern.replace(text, "<url>")
        return longTokenPattern.replace(withoutUrls, "<token>").take(MAX_LINE_CHARS)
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
                crashFileFor(app).writeText(snapshot().joinToString("\n"))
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
                synchronized(this) { if (lines.isEmpty()) previous.forEach(lines::addLast) }
            }
        }.start()
    }

    private fun crashFileFor(context: Context): File =
        File(File(context.cacheDir, "diagnostics").apply { mkdirs() }, CRASH_FILE)

    /**
     * Writes the trail to the file the share sheet hands over. Off the main thread: this is a file
     * write the person is waiting on, not a reason to drop frames.
     */
    suspend fun share(context: Context) = withContext(Dispatchers.IO) {
        val file = runCatching { writeTo(context) }.getOrNull() ?: return@withContext
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return@withContext
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Wave · diagnóstico")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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

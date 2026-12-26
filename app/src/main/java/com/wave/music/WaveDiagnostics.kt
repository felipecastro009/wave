package com.wave.music

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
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
 * file the person can share. The contract of the lines is unchanged: no URL, no IP, no token, no
 * cookie, no raw media id. Anything added to it has to keep that.
 */
internal object WaveDiagnostics {
    /** Enough for a whole liked collection and the crash after it; small enough to be a fixed cost. */
    private const val MAX_LINES = 2000
    private const val FILE_NAME = "diagnostico.txt"

    private val lines = ArrayDeque<String>()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    val enabled: Boolean get() = BuildConfig.DEBUG || BuildConfig.DIAG_LOG

    @Synchronized
    fun record(message: String) {
        if (!enabled) return
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast("${stamp.format(Date())} $message")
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
                writeTo(app)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * Brings the previous run's trail back into the ring. A hang or a kill that never reached the
     * handler leaves its file behind, and starting empty would throw away the only record of it.
     */
    fun restoreFromDisk(context: Context) {
        if (!enabled) return
        runCatching {
            val file = fileFor(context)
            if (!file.isFile) return
            val previous = file.readLines().takeLast(MAX_LINES)
            synchronized(this) {
                if (lines.isEmpty()) previous.forEach(lines::addLast)
            }
        }
    }

    private fun fileFor(context: Context): File =
        File(File(context.cacheDir, "diagnostics").apply { mkdirs() }, FILE_NAME)

    /** Writes the trail to the file the share sheet hands over, and to the one the crash handler fills. */
    fun writeTo(context: Context): File {
        val file = fileFor(context)
        val header = buildString {
            appendLine("Wave ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            appendLine("linhas: ${snapshot().size}")
            appendLine()
        }
        file.writeText(header + snapshot().joinToString("\n"))
        return file
    }

    /**
     * Writes the trail to a file and opens the share sheet for it.
     *
     * Sharing is the only way a release build leaves the phone: the repository has no server, and a
     * support channel that needs one would be a bigger promise than this feature makes.
     */
    fun share(context: Context) {
        val file = writeTo(context)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Wave · diagnóstico")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

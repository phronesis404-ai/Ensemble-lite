package app.myspoti.host.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import app.myspoti.spotify.report.DiagnosticDigest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves enough information about the previous process to investigate a launch crash. */
object LastExit {
    private const val FILE = "last_crash.txt"
    private const val STAGE_FILE = "last_startup_stage.txt"
    private const val PREFS = "last_exit"
    private const val SEEN = "seen_at"
    private const val MAX_TRACE_BYTES = 96 * 1024
    private const val MAX_TRACE_LINES = 120

    /** Called first thing at start: records future uncaught exceptions and collects the last exit. */
    fun install(context: Context) {
        val app = context.applicationContext
        // Read before any new checkpoint overwrites the previous process's last-known startup step.
        val previousStage = readStage(app)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { saveUncaughtCrash(app, thread.name, error, readStage(app)) }
                .onFailure { android.util.Log.e("Myspoti", "Could not save crash report", it) }
            previous?.uncaughtException(thread, error)
        }
        runCatching { reportCrashFile(app) }
        runCatching { reportExitInfo(app, previousStage) }
        if (!exportPending(app) && !isDebugBuild(app)) File(app.filesDir, FILE).delete()
        markStage(app, "Application.onCreate: crash monitor installed")
    }

    /** Durable debug-build breadcrumb, updated immediately before important startup steps. */
    fun markStage(context: Context, stage: String) {
        if (!isDebugBuild(context)) return
        runCatching {
            val file = File(context.filesDir, STAGE_FILE)
            FileOutputStream(file, false).use { out ->
                out.write("last startup checkpoint: ${stage.take(160)}\n".toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        }.onFailure { AppLog.d("startup checkpoint could not be saved: ${it.javaClass.simpleName}") }
    }

    private fun readStage(context: Context): String? =
        runCatching { File(context.filesDir, STAGE_FILE).takeIf { it.isFile }?.readText()?.trim()?.take(200) }
            .getOrNull()?.takeIf { it.isNotEmpty() }

    private fun saveUncaughtCrash(context: Context, thread: String, error: Throwable, stage: String?) {
        val report = buildString {
            appendLine("Uncaught Java/Kotlin exception")
            appendLine("time: ${timestamp(System.currentTimeMillis())}")
            appendLine("thread: ${DiagnosticDigest.mask(thread)}")
            appendLine("app: ${context.packageName} (${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
            appendLine("device: ${DiagnosticDigest.mask("${Build.MANUFACTURER} ${Build.MODEL}")}")
            appendLine("last checkpoint: ${stage ?: "not recorded"}")
            appendThrowable(error)
        }
        writeCrashFile(context, report)
    }

    private fun StringBuilder.appendThrowable(error: Throwable) {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        fun add(current: Throwable, prefix: String, depth: Int) {
            if (depth > 4 || !seen.add(current)) return
            val message = current.message?.let { ": ${DiagnosticDigest.mask(it).take(500)}" }.orEmpty()
            appendLine("$prefix${current.javaClass.name}$message")
            current.stackTrace.take(80).forEach { appendLine("  at ${DiagnosticDigest.mask(it.toString())}") }
            current.suppressed.take(3).forEach { add(it, "suppressed: ", depth + 1) }
            current.cause?.let { add(it, "caused by: ", depth + 1) }
        }
        add(error, "", 0)
    }

    private fun writeCrashFile(context: Context, text: String) {
        FileOutputStream(File(context.filesDir, FILE), false).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
    }

    private fun reportCrashFile(context: Context) {
        val file = File(context.filesDir, FILE)
        if (!file.isFile) return
        AppLog.d("saved previous-run exception report (${file.length()} bytes)")
        file.useLines { lines -> lines.take(80).forEach { AppLog.d(it) } }
    }

    private fun reportExitInfo(context: Context, previousStage: String?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 8)
            .filter { it.timestamp > seen }
            .sortedBy { it.timestamp }
        if (exits.isEmpty()) return

        val report = StringBuilder()
        for (exit in exits) {
            if (exit.reason == ApplicationExitInfo.REASON_USER_REQUESTED ||
                exit.reason == ApplicationExitInfo.REASON_USER_STOPPED ||
                exit.reason == ApplicationExitInfo.REASON_EXIT_SELF ||
                exit.reason == ApplicationExitInfo.REASON_SIGNALED) continue

            val reason = when (exit.reason) {
                ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
                ApplicationExitInfo.REASON_CRASH -> "Java/app crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                else -> "other/system reason"
            }
            val summary = "previous exit at ${timestamp(exit.timestamp)}: $reason"
            AppLog.d(summary)
            report.appendLine(summary)
            report.appendLine("Android reason code: ${exit.reason}")
            report.appendLine("process: ${DiagnosticDigest.mask(exit.processName ?: context.packageName)}")
            report.appendLine("description: ${exit.description?.let(DiagnosticDigest::mask) ?: "(none)"}")
            report.appendLine("status: ${exit.status}; importance: ${exit.importance}")
            report.appendLine("memory at exit: PSS ${exit.pss} KB; RSS ${exit.rss} KB")
            report.appendLine("previous launch checkpoint: ${previousStage ?: "not recorded"}")

            val trace = readTrace(exit)
            if (trace == null) {
                report.appendLine("Android did not provide a stack/trace for this exit.")
            } else if (exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || !looksLikeText(trace)) {
                val lines = tombstoneLines(trace)
                if (lines.isEmpty()) report.appendLine("trace was present but contained no readable crash lines.")
                else {
                    report.appendLine("readable crash trace details:")
                    lines.forEach { report.appendLine(DiagnosticDigest.mask(it)) }
                }
            } else {
                report.appendLine(if (exit.reason == ApplicationExitInfo.REASON_ANR) "ANR thread trace:" else "Android-provided crash trace:")
                trace.toString(Charsets.UTF_8).lineSequence()
                    .filter { it.isNotBlank() }
                    .take(MAX_TRACE_LINES)
                    .forEach { report.appendLine(DiagnosticDigest.mask(it).take(500)) }
            }
            report.appendLine()
        }

        if (report.isNotEmpty() && isDebugBuild(context)) {
            // Keep the record locally until it is safely copied to Downloads. If writing fails,
            // leave SEEN unchanged so Android's exit record is retried on the next start.
            val saved = runCatching {
                File(context.filesDir, FILE).appendText(report.toString(), Charsets.UTF_8)
            }.isSuccess
            if (!saved) return
        }
        exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong(SEEN, it).apply() }
    }

    private fun readTrace(exit: ApplicationExitInfo): ByteArray? = runCatching {
        val stream = exit.traceInputStream ?: return null
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var remaining = MAX_TRACE_BYTES
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (count <= 0) break
                out.write(buffer, 0, count)
                remaining -= count
            }
            out.toByteArray().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    private fun looksLikeText(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val sample = bytes.take(4096)
        val printable = sample.count { byte ->
            val c = byte.toInt() and 0xff
            c == 9 || c == 10 || c == 13 || c in 0x20..0x7e || c >= 0xc2
        }
        return printable.toDouble() / sample.size >= 0.75
    }

    private fun timestamp(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(ms))

    /** Debug-only, user-visible crash export. It stays on-device and is never uploaded automatically. */
    private fun exportPending(context: Context): Boolean {
        if (!isDebugBuild(context)) return false
        val file = File(context.filesDir, FILE)
        if (!file.isFile) return false
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Ensemble-debug-crash-$stamp.txt")
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Ensemble diagnostics")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return false
        return try {
            val text = buildString {
                appendLine("Ensemble debug crash report")
                appendLine("Saved locally after an earlier crash. It is not uploaded automatically.")
                appendLine("Review before sharing; exception messages may contain device or file details.")
                appendLine()
                append(file.readText())
            }
            resolver.openOutputStream(uri, "w")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(text) }
                ?: throw java.io.IOException("could not open crash report")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            file.delete()
            AppLog.d("previous crash report copied to Downloads/Ensemble diagnostics")
            true
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            AppLog.d("could not copy previous crash report to Downloads: ${error.javaClass.simpleName}")
            false
        }
    }

    private fun isDebugBuild(context: Context): Boolean =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Extract the readable abort, signal, library and function names from a binary native tombstone. */
    internal fun tombstoneLines(bytes: ByteArray): List<String> {
        val strings = ArrayList<String>()
        val current = StringBuilder()
        fun flush() { if (current.length >= 6) strings += current.toString(); current.setLength(0) }
        for (byte in bytes) {
            val c = byte.toInt() and 0xff
            if (c in 0x20..0x7e) current.append(c.toChar()) else flush()
        }
        flush()
        val wanted = Regex("abort|signal|SIG[A-Z]+|JNI|Exception|Error|\\.so\\b|\\.apk|java_|Java_|onnx|art::", RegexOption.IGNORE_CASE)
        return strings.filter { wanted.containsMatchIn(it) }.distinct().take(40).map { it.take(200) }
    }
}

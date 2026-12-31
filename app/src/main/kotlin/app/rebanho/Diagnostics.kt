package app.rebanho

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What went wrong, kept on the phone so the person can see it and send it on without a computer:
 * errors the app caught or died of (a small file), how the system ended the app the last times
 * (Android 11+), and the app's own recent log. Nothing from other apps; hosts and user names of
 * the saved computers are masked in the report.
 */
object Diagnostics {
    private const val TAG = "Rebanho"
    private const val MAX_BYTES = 64 * 1024
    private lateinit var dir: File

    fun install(context: Context) {
        dir = File(context.filesDir, "diag").apply { mkdirs() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { write("CRASH", "thread ${thread.name}", e) }
            previous?.uncaughtException(thread, e)
        }
    }

    /** An error the app survived, kept for the report. */
    fun record(what: String, e: Throwable) {
        Log.e(TAG, what, e)
        if (::dir.isInitialized) runCatching { write("ERROR", what, e) }
    }

    /** How many errors are kept (for the settings row). */
    fun count(): Int = if (!::dir.isInitialized) 0 else
        runCatching { file().readLines().count { it.startsWith("=== ") } }.getOrDefault(0)

    fun clear() {
        if (::dir.isInitialized) { file().delete(); old().delete() }
    }

    private fun file() = File(dir, "errors.log")
    private fun old() = File(dir, "errors.old.log")

    @Synchronized
    private fun write(kind: String, what: String, e: Throwable) {
        val f = file()
        // Two files of up to 64 KB: the newest errors, and the ones before them.
        if (f.length() > MAX_BYTES) { old().delete(); f.renameTo(old()) }
        f.appendText("=== ${stamp(System.currentTimeMillis())} $kind $what\n${Log.getStackTraceString(e).take(6000)}\n")
    }

    private fun stamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    /** The whole report, as text to read or share. */
    fun report(context: Context): String = buildString {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        appendLine("Rebanho ${info?.versionName} (${if (Build.VERSION.SDK_INT >= 28) info?.longVersionCode else ""})")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Report: ${stamp(System.currentTimeMillis())}")
        appendLine()

        appendLine("## How the app ended, last times")
        if (Build.VERSION.SDK_INT >= 30) {
            val exits = runCatching {
                context.getSystemService(ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(context.packageName, 0, 15)
            }.getOrDefault(emptyList())
            if (exits.isEmpty()) appendLine("(none recorded)")
            exits.forEach { x ->
                appendLine("- ${stamp(x.timestamp)} ${reason(x.reason)} · ${importance(x.importance)}${x.description?.let { " · $it" } ?: ""}")
                // An ANR's trace says where it was stuck: the main thread's part is enough.
                if (x.reason == ApplicationExitInfo.REASON_ANR) {
                    runCatching { x.traceInputStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                        ?.let { mainThread(it) }?.let { appendLine(it.prependIndent("    ")) }
                }
            }
        } else appendLine("(Android 11 or newer only)")
        appendLine()

        appendLine("## Errors")
        val errors = listOf(old(), file()).filter { ::dir.isInitialized && it.exists() }.joinToString("") { it.readText() }
        appendLine(errors.ifBlank { "(none)" })
        appendLine()

        appendLine("## Recent log")
        appendLine(ownLog().ifBlank { "(empty)" })
    }.let { mask(context, it) }

    /** This process's own lines: an app may read those without any permission. */
    private fun ownLog(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-t", "600", "-v", "time", "--pid=${Process.myPid()}")
            .redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { r -> r.readLines() }
            // Runtime chatter (GC, JIT, graphics) says nothing about the app.
            .filterNot { l -> NOISE.any { l.contains(it) } }
            .takeLast(300).joinToString("\n")
    }.getOrDefault("")

    private val NOISE = listOf("/art ", "art     :", "Choreographer", "OpenGLRenderer", "EGL_emulation", "chatty", "ziparchive", "nativeloader", "GraphicsEnvironment", "JIT ", "Compiler allocated")

    private fun mainThread(trace: String): String {
        val start = trace.indexOf("\"main\"").takeIf { it >= 0 } ?: return trace.take(3000)
        val end = trace.indexOf("\n\n", start).takeIf { it > start } ?: trace.length
        return trace.substring(start, end).take(3000)
    }

    /** The saved computers' addresses and user names, and home folders, become placeholders. */
    private fun mask(context: Context, text: String): String {
        var out = text.replace(Regex("/(Users|home)/[^/\\s]+"), "~")
        val servers = runCatching { (context.applicationContext as RebanhoApp).settings.servers }.getOrDefault(emptyList())
        servers.forEachIndexed { i, s ->
            if (s.host.length >= 3) out = out.replace(s.host, "<host${i + 1}>")
            if (s.user.length >= 3) out = out.replace(Regex("\\b${Regex.escape(s.user)}\\b"), "<user>")
        }
        return out
    }

    private fun reason(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH (native)"
        ApplicationExitInfo.REASON_ANR -> "ANR (not responding)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much resource use"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by signal"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
        ApplicationExitInfo.REASON_USER_STOPPED -> "force stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        ApplicationExitInfo.REASON_FREEZER -> "frozen"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "app updated"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "reason $r"
    }

    private fun importance(i: Int) = when {
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "on screen"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "background service"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
        else -> "in background"
    }
}

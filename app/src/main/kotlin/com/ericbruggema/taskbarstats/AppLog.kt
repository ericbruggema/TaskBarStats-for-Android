package com.ericbruggema.taskbarstats

import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Logboek en foutafhandeling van de app (zelfde idee als `Diag` in de Windows-versie).
 *
 * - `app.log` (max. 256 KB, daarna `app.log.old`): gebeurtenissen, waarschuwingen en fouten, ook op de achtergrond (service, widget).
 * - `crash-<datum>-<soort>.txt` (laatste 30): per fout een eigen rapport met de volledige stack (ook de oorzaken), versie, toestel,
 *   geheugen en de laatste logregels. Elke thread valt onder de vangnet-handler; een crash buiten Java (native), een ANR en een proces
 *   dat Android stopt komen via `ApplicationExitInfo` bij de volgende start in een rapport.
 * - Alles staat in de app-map op de telefoon (`Android/data/<pakket>/files/logs`, ook via USB of `adb pull`); in de app zelf staan
 *   ze onder Instellingen > Over > Logs en crashrapporten, met kopiëren, delen en alles als zip bewaren. Er wordt niets vanzelf verstuurd.
 */
object AppLog {
    private const val MAX_LOG = 256 * 1024L
    private const val MAX_CRASHES = 30
    private const val MAX_REPORTS_PER_PROCESS = 25
    private const val PREFS = "applog"

    private val lock = Any()
    private val seen = HashMap<String, Int>()
    private val recent = ArrayDeque<String>()
    private var app: Application? = null
    private var logDir: File? = null
    private var reports = 0
    private val started = SystemClock.elapsedRealtime()

    /** Naam van een crashrapport van de vorige keer dat de gebruiker nog niet heeft gezien (null = niets te melden). */
    var pendingCrash by mutableStateOf<String?>(null)
        private set

    /** Een bestand in de logmap. */
    data class LogFile(val file: File, val isCrash: Boolean) {
        val name: String get() = file.name
    }

    // ------------------------------------------------------------------------------------------------ start

    /** Aan te roepen als eerste in [TaskBarApp.onCreate]: zet de map, het vangnet en leest wat er de vorige keer mis ging. */
    fun init(app: Application) {
        if (this.app != null) return
        this.app = app
        logDir = pickDir(app)
        installHandler()
        i("session", "Start " + version(app) + " on " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
        pendingCrash = prefs(app).getString("pending", null)
        if (Build.VERSION.SDK_INT >= 30) {
            try { checkExitReasons(app) } catch (e: Exception) { w("session", "Exit reasons could not be read: " + e.message) }
        }
    }

    /** De app-map op de telefoon (zichtbaar via USB); valt terug op de interne map als die niet bestaat. */
    private fun pickDir(app: Application): File {
        val ext = try { app.getExternalFilesDir("logs") } catch (_: Exception) { null }
        if (ext != null && (ext.isDirectory || ext.mkdirs())) return ext
        return File(app.filesDir, "logs").also { it.mkdirs() }
    }

    /** Map met de logbestanden (leeg pad als [init] nog niet is aangeroepen). */
    fun dir(): File = logDir ?: File("")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun version(ctx: Context): String = try {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        (p.versionName ?: "?") + " (" + (if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()) + ")"
    } catch (_: Exception) { "?" }

    // ------------------------------------------------------------------------------------------------ schrijven

    fun i(tag: String, msg: String) = write("INFO", tag, msg)

    /** Waarschuwing; dezelfde tekst wordt maar één keer vastgelegd. */
    fun w(tag: String, msg: String) {
        synchronized(lock) { val n = (seen["w|$tag|$msg"] ?: 0); if (n >= 1) return; seen["w|$tag|$msg"] = n + 1 }
        write("WARN", tag, msg)
    }

    /** Foutregel met stack in het log (zonder eigen rapport; voor een fout die je wel wilt zien maar niet als crash). */
    fun e(tag: String, msg: String, t: Throwable? = null) = write("ERROR", tag, if (t == null) msg else msg + "\n" + Log.getStackTraceString(t))

    /**
     * Vervanger van een lege `catch`: de fout was verwacht of niet erg, maar laat wel een spoor achter (per plek de eerste 3 keer).
     */
    fun swallow(tag: String, t: Throwable) {
        val key = "s|" + tag + "|" + t.javaClass.name + "|" + (t.stackTrace.firstOrNull()?.toString() ?: "")
        synchronized(lock) { val n = (seen[key] ?: 0) + 1; seen[key] = n; if (n > 3) return }
        write("SWALLOWED", tag, t.javaClass.simpleName + ": " + (t.message ?: ""))
    }

    /**
     * Een echte fout die is opgevangen terwijl de app doorgaat: regel in het log én een eigen rapport met de volledige stack.
     * Dezelfde fout wordt hooguit 3 keer vastgelegd (een fout in een lus zou de map vullen).
     */
    fun report(tag: String, msg: String, t: Throwable) {
        val key = "r|" + tag + "|" + t.javaClass.name + "|" + (t.stackTrace.firstOrNull()?.toString() ?: "")
        synchronized(lock) {
            val n = (seen[key] ?: 0) + 1; seen[key] = n
            if (n > 3 || reports >= MAX_REPORTS_PER_PROCESS) return
            reports++
        }
        e(tag, msg, t)
        saveReport("Error in $tag (the app kept running)", t, msg, fatal = false)
    }

    private fun write(level: String, tag: String, msg: String) {
        val line = stamp() + " " + level.padEnd(9) + " [" + tag + "] " + msg.replace("\r", "").replace("\n", "\n    ")
        Log.println(when (level) { "ERROR", "FATAL" -> Log.ERROR; "WARN" -> Log.WARN; else -> Log.INFO }, "TaskBarStats", "[$tag] $msg")
        synchronized(lock) {
            recent.addLast(line); while (recent.size > 60) recent.removeFirst()
            val d = logDir ?: return
            try {
                d.mkdirs()
                val f = File(d, "app.log")
                if (f.exists() && f.length() > MAX_LOG) { File(d, "app.log.old").delete(); f.renameTo(File(d, "app.log.old")) }
                f.appendText(line + "\n")
            } catch (_: Exception) { /* het logboek mag de app nooit hinderen */ }
        }
    }

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    // ------------------------------------------------------------------------------------------------ vangnet

    private fun installHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            try {
                val f = saveReport("FATAL: uncaught exception in thread '" + thread.name + "' (the app stopped)", t, null, fatal = true)
                write("FATAL", "crash", t.javaClass.name + ": " + t.message)
                if (f != null) app?.let { prefs(it).edit().putString("pending", f.name).commit() }   // commit: het proces stopt zo meteen
            } catch (_: Throwable) { /* nooit zelf een tweede fout veroorzaken */ }
            previous?.uncaughtException(thread, t)
        }
    }

    /** Wat Android over de vorige processen weet: een native crash, ANR of een proces dat het systeem stopte. */
    @androidx.annotation.RequiresApi(30)
    private fun checkExitReasons(app: Application) {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val p = prefs(app)
        val last = p.getLong("exit_seen", 0L)
        val weekAgo = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        var newest = last
        for (info in am.getHistoricalProcessExitReasons(app.packageName, 0, 10).sortedBy { it.timestamp }) {
            if (info.timestamp <= last || info.timestamp < weekAgo) continue
            newest = maxOf(newest, info.timestamp)
            val what = when (info.reason) {
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
                android.app.ApplicationExitInfo.REASON_ANR -> "ANR (the app did not respond)"
                android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "The app failed to start"
                android.app.ApplicationExitInfo.REASON_CRASH -> null   // een Java-crash heeft het vangnet zelf al vastgelegd
                android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> { w("session", "Android stopped the app: low memory (" + Date(info.timestamp) + ")"); null }
                android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> { w("session", "Android stopped the app: excessive resource usage (" + Date(info.timestamp) + ")"); null }
                else -> null
            } ?: continue
            val trace = try { info.traceInputStream?.use { it.readBytes().take(60_000).toByteArray().toString(Charsets.UTF_8) } } catch (_: Exception) { null }
            val f = saveReport(what + " (found at the next start)", null,
                "At " + Date(info.timestamp) + ", process '" + info.processName + "': " + info.description + "\nstatus " + info.status + ", importance " + info.importance + ", rss " + (info.rss shr 10) + " MB\n" + (trace ?: ""), fatal = true)
            if (f != null && pendingCrash == null) { pendingCrash = f.name; p.edit().putString("pending", f.name).apply() }
        }
        if (newest > last) p.edit().putLong("exit_seen", newest).apply()
    }

    // ------------------------------------------------------------------------------------------------ rapporten

    /** Schrijft een crashrapport; geeft het bestand terug (null als het niet lukte). Mag nooit een fout geven. */
    fun saveReport(kind: String, t: Throwable?, raw: String?, fatal: Boolean): File? = try {
        val d = logDir ?: return null
        d.mkdirs()
        val slug = if (fatal) "fatal" else "error"
        val base = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var f = File(d, "crash-$base-$slug.txt")
        var n = 2
        while (f.exists()) f = File(d, "crash-$base-$slug-${n++}.txt")
        f.writeText(buildReport(kind, t, raw))
        write("INFO", "crash", "Crash report saved: " + f.name)
        d.listFiles()?.filter { x -> x.name.startsWith("crash-") && x.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }?.drop(MAX_CRASHES)?.forEach { it.delete() }
        f
    } catch (_: Throwable) { null }

    private fun buildReport(kind: String, t: Throwable?, raw: String?): String {
        val sb = StringBuilder()
        sb.append("TaskBarStats for Android crash report - https://github.com/ericbruggema/TaskBarStats-for-Android\n")
        sb.append("Kind: ").append(kind).append('\n')
        sb.append("Time: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
        app?.let { sb.append("Version: ").append(version(it)).append('\n') }
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append("), ")
            .append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", ").append(Build.SUPPORTED_ABIS.firstOrNull() ?: "?").append('\n')
        val rt = Runtime.getRuntime()
        sb.append("Memory: ").append((rt.totalMemory() - rt.freeMemory()) shr 20).append(" of ").append(rt.maxMemory() shr 20).append(" MB heap, process up ")
            .append((SystemClock.elapsedRealtime() - started) / 1000).append(" s, threads ").append(Thread.activeCount()).append('\n')
        sb.append("\n--- error ---\n")
        if (t != null) sb.append(Log.getStackTraceString(t)) else sb.append(raw ?: "(no details)")
        if (t != null && raw != null) sb.append('\n').append(raw)
        sb.append("\n\n--- last log lines ---\n")
        val lines = synchronized(lock) { recent.toList() }
        if (lines.isEmpty()) sb.append("(none)\n")
        lines.forEach { sb.append(it).append('\n') }
        return sb.toString()
    }

    // ------------------------------------------------------------------------------------------------ teruglezen

    /** Crashrapporten (nieuwste eerst), dan app.log en app.log.old. */
    fun files(): List<LogFile> {
        val d = logDir ?: return emptyList()
        val all = d.listFiles()?.toList() ?: return emptyList()
        val crashes = all.filter { it.name.startsWith("crash-") && it.name.endsWith(".txt") }.sortedByDescending { it.lastModified() }.map { LogFile(it, true) }
        val logs = listOf("app.log", "app.log.old").map { File(d, it) }.filter { it.exists() }.map { LogFile(it, false) }
        return crashes + logs
    }

    fun crashCount(): Int = files().count { it.isCrash }

    /** Leest een bestand; een lang bestand wordt van achteren begrensd. */
    fun read(f: File, maxChars: Int = 200_000): String = try {
        val t = f.readText()
        if (t.length > maxChars) "…\n" + t.takeLast(maxChars) else t
    } catch (_: Exception) { "" }

    /** Alle bestanden en een diagnoserapport in één zip. Geeft het aantal bestanden terug. */
    fun exportZip(out: OutputStream): Int {
        var n = 0
        ZipOutputStream(out).use { z ->
            fun add(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry(); n++ }
            add("report.txt", diagnostics().toByteArray())
            for (f in files()) add((if (f.isCrash) "crashes/" else "") + f.name, try { f.file.readBytes() } catch (_: Exception) { ByteArray(0) })
        }
        return n
    }

    /** Korte tekst om bij een bugmelding te plakken: versie, toestel en de laatste logregels. */
    fun diagnostics(): String {
        val sb = StringBuilder()
        sb.append("TaskBarStats for Android ").append(app?.let { version(it) } ?: "?").append(" - https://github.com/ericbruggema/TaskBarStats-for-Android\n")
        sb.append("Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append("), ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        sb.append("Crash reports saved: ").append(crashCount()).append('\n')
        sb.append("--- last log lines ---\n")
        val lines = synchronized(lock) { recent.toList() }
        if (lines.isEmpty()) sb.append("(none)\n")
        lines.forEach { sb.append(it).append('\n') }
        return sb.toString()
    }

    /** Verwijdert alle crashrapporten (de logbestanden blijven). */
    fun clearCrashes(): Int {
        var n = 0
        files().filter { it.isCrash }.forEach { if (it.file.delete()) n++ }
        clearPending()
        return n
    }

    fun clearPending() {
        pendingCrash = null
        app?.let { prefs(it).edit().remove("pending").apply() }
    }

    // ------------------------------------------------------------------------------------------------ delen

    /** Zet de tekst op het klembord. */
    fun copy(ctx: Context, text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("TaskBarStats for Android", text))
    }

    /** Deelt tekst via het deelmenu van Android (mail, berichten, ...). */
    fun shareText(ctx: Context, subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
        try { ctx.startActivity(Intent.createChooser(send, subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { swallow("share", e) }
    }

    /** Maakt een zip van alles en deelt die via het deelmenu (FileProvider; de zip staat tijdelijk in de cache). */
    fun shareZip(ctx: Context) {
        try {
            val dir = File(ctx.cacheDir, "logs-export").also { it.mkdirs(); it.listFiles()?.forEach { f -> f.delete() } }
            val zip = File(dir, "TaskBarStats-Android-logs-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + ".zip")
            zip.outputStream().use { exportZip(it) }
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", zip)
            val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "TaskBarStats for Android logs").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(send, "TaskBarStats for Android logs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { report("share", "Sharing the logs failed", e) }
    }
}

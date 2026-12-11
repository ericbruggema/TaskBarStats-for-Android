package com.ericbruggema.taskbarstats

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Meldingen per app, eens per minuut nagekeken zolang de live-monitor draait: daglimiet per app, veel verkeer op de
 * achtergrond, hoge CPU, veel geheugen en veel accugebruik. Houdt dan ook bij welke apps opnieuw opstarten.
 */
object AppAlerts {
    private const val EVERY_MS = 60_000L
    private const val BATTERY_EVERY_MS = 15 * 60_000L
    private const val REPEAT_MS = 30 * 60_000L

    private var lastRun = 0L
    private var lastBattery = 0L
    private val busy = AtomicBoolean(false)
    private val warned = HashMap<String, Long>()
    private val highCpu = HashSet<String>()
    private val pids = HashMap<String, Int>()
    private val restarts = ConcurrentHashMap<String, Int>()

    /** Hoe vaak deze app opnieuw is opgestart sinds de monitor meekijkt. */
    fun restartCount(pkg: String) = restarts[pkg] ?: 0

    /** Pakket -> daglimiet in MB. */
    fun limits(ctx: Context): Map<String, Int> =
        StatusBarOverlay.prefs(ctx).getStringSet("app_limits", emptySet()).orEmpty().mapNotNull {
            val mb = it.substringAfter('=', "").toIntOrNull() ?: return@mapNotNull null
            it.substringBefore('=') to mb
        }.toMap()

    fun setLimit(ctx: Context, pkg: String, mb: Int) {
        val m = limits(ctx).toMutableMap()
        if (mb <= 0) m.remove(pkg) else m[pkg] = mb
        StatusBarOverlay.prefs(ctx).edit().putStringSet("app_limits", m.map { "${it.key}=${it.value}" }.toSet())
            .remove("alerted_applimit_$pkg").apply()   // nieuwe limiet: vandaag mag hij opnieuw melden
    }

    fun tick(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        if (lastRun != 0L && now - lastRun < EVERY_MS) return
        if (limits(ctx).isEmpty() && Alerts.rules.none { it.perApp && Alerts.enabled(ctx, it) }) return
        if (!busy.compareAndSet(false, true)) return
        lastRun = now
        val app = ctx.applicationContext
        thread(name = "app-alerts") {
            try { run(app) } catch (ex: Exception) { AppLog.swallow("app-alerts", ex) } finally { busy.set(false) }
        }
    }

    private fun label(ctx: Context, pkg: String) = try {
        ctx.packageManager.getApplicationInfo(pkg, 0).loadLabel(ctx.packageManager).toString()
    } catch (_: Exception) { pkg }

    /** Eigen app en kernonderdelen van Android overslaan: daar kun je toch niets aan doen. */
    private fun packageOf(ctx: Context, uid: Int): String? {
        if (uid % 100_000 < 10_000) return null
        val pkg = ctx.packageManager.getPackagesForUid(uid)?.firstOrNull() ?: return null
        return pkg.takeIf { it != ctx.packageName }
    }

    private fun onceToday(ctx: Context, key: String): Boolean {
        val today = AppData.dayStart()
        val prefs = StatusBarOverlay.prefs(ctx)
        if (prefs.getLong("alerted_$key", 0) == today) return false
        prefs.edit().putLong("alerted_$key", today).apply()
        return true
    }

    private fun again(key: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        val before = warned[key]
        if (before != null && now - before < REPEAT_MS) return false
        warned[key] = now
        return true
    }

    private fun id(kind: String, pkg: String) = 1000 + (("$kind/$pkg").hashCode() and 0xFFFFF)

    private fun run(ctx: Context) {
        val bgRule = Alerts.rule("appbg"); val cpuRule = Alerts.rule("appcpu"); val ramRule = Alerts.rule("appram"); val battRule = Alerts.rule("appbatt")
        val limits = limits(ctx)
        if (AppData.hasUsageAccess(ctx) && (limits.isNotEmpty() || Alerts.enabled(ctx, bgRule))) {
            val usage = AppUsage.byUid(ctx, AppData.dayStart())
            for ((pkg, mb) in limits) {
                val uid = try { ctx.packageManager.getApplicationInfo(pkg, 0).uid } catch (_: Exception) { continue }
                val used = ((usage[uid]?.total ?: 0L) / 1_048_576).toInt()
                if (used >= mb && onceToday(ctx, "applimit_$pkg"))
                    Alerts.post(ctx, "applimit", id("applimit", pkg), ctx.getString(R.string.alert_msg_applimit, label(ctx, pkg), used, mb), pkg)
            }
            if (Alerts.enabled(ctx, bgRule)) {
                val thr = Alerts.threshold(ctx, bgRule)
                for ((uid, net) in usage) {
                    val mb = (net.bg / 1_048_576).toInt()
                    if (mb < thr) continue
                    val pkg = packageOf(ctx, uid) ?: continue
                    if (onceToday(ctx, "appbg_$pkg")) Alerts.post(ctx, "appbg", id("appbg", pkg), ctx.getString(bgRule.message, label(ctx, pkg), mb), pkg)
                }
            }
        }
        if (ShizukuCpu.state != ShizukuCpu.State.ACTIVE) return
        val procs = AppData.processes(ctx) ?: return
        for (p in procs) {
            if (p.pkg == null || p.name != p.pkg) continue   // alleen het hoofdproces telt als herstart
            val before = pids.put(p.name, p.pid)
            if (before != null && before != p.pid) restarts.merge(p.pkg, 1, Int::plus)
        }
        val byPkg = procs.filter { it.pkg != null && it.pkg != ctx.packageName }.groupBy { it.pkg!! }
        if (Alerts.enabled(ctx, cpuRule)) {
            val thr = Alerts.threshold(ctx, cpuRule)
            val cores = Runtime.getRuntime().availableProcessors()
            val nowHigh = HashSet<String>()
            for ((pkg, list) in byPkg) {
                // top telt per kern (800% = alle acht vol); de drempel gaat over de hele processor
                val cpu = (list.sumOf { it.cpu.toDouble() } / cores).toInt()
                if (cpu < thr) continue
                nowHigh += pkg
                // pas melden als het twee metingen achter elkaar hoog is, anders is elke app-start een melding
                if (pkg in highCpu && again("cpu/$pkg")) Alerts.post(ctx, "appcpu", id("appcpu", pkg), ctx.getString(cpuRule.message, label(ctx, pkg), cpu), pkg)
            }
            highCpu.clear(); highCpu.addAll(nowHigh)
        }
        if (Alerts.enabled(ctx, ramRule)) {
            val thr = Alerts.threshold(ctx, ramRule)
            for ((pkg, list) in byPkg) {
                val mb = (list.sumOf { it.rssKb } / 1024).toInt()
                if (mb >= thr && again("ram/$pkg")) Alerts.post(ctx, "appram", id("appram", pkg), ctx.getString(ramRule.message, label(ctx, pkg), mb), pkg)
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (Alerts.enabled(ctx, battRule) && (lastBattery == 0L || now - lastBattery >= BATTERY_EVERY_MS)) {
            lastBattery = now
            val report = AppUsage.battery() ?: return
            if (report.capacityMah <= 0) return
            val thr = Alerts.threshold(ctx, battRule)
            for ((uid, use) in report.byUid) {
                val pct = (use.mah * 100 / report.capacityMah).toInt()
                if (pct < thr) continue
                val pkg = packageOf(ctx, uid) ?: continue
                if (onceToday(ctx, "appbatt_$pkg")) Alerts.post(ctx, "appbatt", id("appbatt", pkg), ctx.getString(battRule.message, label(ctx, pkg), pct), pkg)
            }
        }
    }
}

package com.ericbruggema.taskbarstats

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/**
 * Internet per app blokkeren via Shizuku (Android 11+, zonder VPN). Android kent alleen "alles dicht" per app;
 * "alleen wifi" of "alleen mobiel" maken we door de blokkade bij elke netwerkwissel aan of uit te zetten, en dat werkt
 * dus alleen zolang de live-monitor draait. Android wist de blokkades bij een herstart van het toestel.
 */
object Firewall {
    const val WIFI = 1
    const val MOBILE = 2

    /** Telt op bij elke wijziging, zodat schermen zich verversen. */
    var version by mutableIntStateOf(0)
        private set

    /** App kan niet geblokkeerd of beperkt worden. */
    const val LOCKED = 2
    /** Systeemapp: alleen na een uitdrukkelijke keuze van de gebruiker. */
    const val SYSTEM = 1
    const val NORMAL = 0

    fun protection(ctx: Context, pkg: String): Int {
        if (pkg == ctx.packageName || pkg == "moe.shizuku.privileged.api") return LOCKED
        val ai = try { ctx.packageManager.getApplicationInfo(pkg, 0) } catch (_: Exception) { return LOCKED }
        if (ai.uid % 100_000 < 10_000) return LOCKED   // kernonderdelen van Android
        return if (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) SYSTEM else NORMAL
    }

    /** Pakket -> welke netwerken geblokkeerd zijn ([WIFI], [MOBILE] of beide). */
    fun rules(ctx: Context): Map<String, Int> =
        StatusBarOverlay.prefs(ctx).getStringSet("fw_rules", emptySet()).orEmpty().mapNotNull {
            val flags = it.substringAfter('=', "").toIntOrNull() ?: return@mapNotNull null
            it.substringBefore('=') to flags
        }.toMap()

    fun get(ctx: Context, pkg: String) = rules(ctx)[pkg] ?: 0

    private fun store(ctx: Context, rules: Map<String, Int>) {
        StatusBarOverlay.prefs(ctx).edit().putStringSet("fw_rules", rules.map { "${it.key}=${it.value}" }.toSet()).apply()
        version++
    }

    private fun onMobile(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun wanted(flags: Int, mobile: Boolean) = flags == (WIFI or MOBILE) || flags and (if (mobile) MOBILE else WIFI) != 0

    private fun push(pkg: String, block: Boolean) = ShizukuCpu.runAction(if (block) 4 else 5, pkg) == 0

    /** Zet de regel voor één app; false als Android het weigert (bijv. te oude versie of geen Shizuku). */
    @Synchronized fun set(ctx: Context, pkg: String, flags: Int): Boolean {
        if (flags != 0 && protection(ctx, pkg) == LOCKED) return false
        val block = flags != 0 && wanted(flags, onMobile(ctx))
        if (!push(pkg, block)) return false
        // controleren dat Android de blokkade echt heeft
        if (block && ShizukuCpu.query(6, pkg)?.contains("deny") != true) return false
        store(ctx, rules(ctx).toMutableMap().apply { if (flags == 0) remove(pkg) else put(pkg, flags) })
        // laatste regel weg: de firewallketen van Android weer uitzetten
        if (rules(ctx).isEmpty()) ShizukuCpu.runAction(8, null)
        // alleen wifi of alleen mobiel: de monitor moet bij netwerkwissels kunnen bijsturen
        if (flags == WIFI || flags == MOBILE) if (!MonitorService.running) try { MonitorService.start(ctx) } catch (ex: Exception) { AppLog.swallow("firewall", ex) }
        return true
    }

    @Synchronized fun apply(ctx: Context) {
        if (ShizukuCpu.query(6, ctx.packageName) == null) return
        val mobile = onMobile(ctx)
        for ((pkg, flags) in rules(ctx)) push(pkg, wanted(flags, mobile))
    }

    fun applyAsync(ctx: Context) {
        val app = ctx.applicationContext
        if (rules(app).isEmpty()) return
        thread(name = "firewall") { try { apply(app) } catch (ex: Exception) { AppLog.swallow("firewall", ex) } }
    }

    /** Noodknop: alles weer toestaan en de firewallketen uitzetten. */
    @Synchronized fun unblockAll(ctx: Context): Boolean {
        var ok = true
        for (pkg in rules(ctx).keys) {
            val installed = try { ctx.packageManager.getApplicationInfo(pkg, 0); true } catch (_: Exception) { false }
            if (installed && !push(pkg, false)) ok = false
        }
        if (ShizukuCpu.runAction(8, null) != 0) ok = false
        if (ok) store(ctx, emptyMap())
        return ok
    }

    private var callback: ConnectivityManager.NetworkCallback? = null

    /** De monitor luistert naar netwerkwissels voor de regels "alleen wifi" / "alleen mobiel". */
    fun watch(ctx: Context) {
        if (callback != null) return
        val app = ctx.applicationContext
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var last: Boolean? = null
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val mobile = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                if (mobile != last) { last = mobile; applyAsync(app) }
            }
        }
        callback = cb
        app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
    }

    fun unwatch(ctx: Context) {
        val cb = callback ?: return
        callback = null
        try { ctx.applicationContext.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) } catch (ex: Exception) { AppLog.swallow("firewall", ex) }
    }
}

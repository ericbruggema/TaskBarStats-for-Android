package com.ericbruggema.taskbarstats

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** Meldingen als een waarde boven een drempel komt (alles standaard uit); één melding per regel per 10 minuten. */
object Alerts {
    /** [perApp] = regel die per app wordt nagekeken (zie [AppAlerts]); de melding noemt dan de app. */
    class Rule(val key: String, val label: Int, val message: Int, val default: Int, val min: Int, val max: Int, val step: Int, val unit: String, val perApp: Boolean = false)

    val rules = listOf(
        Rule("mem", R.string.alert_mem, R.string.alert_msg_mem, 90, 50, 99, 5, "%"),
        Rule("storage", R.string.alert_storage, R.string.alert_msg_storage, 90, 50, 99, 5, "%"),
        Rule("ping", R.string.alert_ping, R.string.alert_msg_ping, 200, 50, 1000, 50, " ms"),
        Rule("temp", R.string.alert_temp, R.string.alert_msg_temp, 42, 30, 60, 1, " °C"),
        Rule("appbg", R.string.alert_appbg, R.string.alert_msg_appbg, 100, 10, 2000, 10, " MB", perApp = true),
        Rule("appcpu", R.string.alert_appcpu, R.string.alert_msg_appcpu, 50, 10, 95, 5, "%", perApp = true),
        Rule("appram", R.string.alert_appram, R.string.alert_msg_appram, 600, 100, 4000, 100, " MB", perApp = true),
        Rule("appbatt", R.string.alert_appbatt, R.string.alert_msg_appbatt, 10, 2, 60, 2, "%", perApp = true),
    )

    private const val COOLDOWN_MS = 10 * 60 * 1000L
    private val last = HashMap<String, Long>()

    fun rule(key: String) = rules.first { it.key == key }
    fun enabled(ctx: Context, r: Rule) = StatusBarOverlay.prefs(ctx).getBoolean("alert_${r.key}_on", false)
    fun threshold(ctx: Context, r: Rule) = StatusBarOverlay.prefs(ctx).getInt("alert_${r.key}_v", r.default)
    fun setEnabled(ctx: Context, r: Rule, on: Boolean) = StatusBarOverlay.prefs(ctx).edit().putBoolean("alert_${r.key}_on", on).apply()
    fun setThreshold(ctx: Context, r: Rule, v: Int) = StatusBarOverlay.prefs(ctx).edit().putInt("alert_${r.key}_v", v.coerceIn(r.min, r.max)).apply()

    private fun value(r: Rule, s: Snapshot): Float? = when (r.key) {
        "mem" -> s.memPercent
        "storage" -> s.storagePercent
        "ping" -> s.pingMs?.toFloat()
        "temp" -> s.tempC
        else -> null
    }

    fun check(ctx: Context, s: Snapshot) {
        val now = SystemClock.elapsedRealtime()
        for ((i, r) in rules.withIndex()) {
            if (r.perApp || !enabled(ctx, r)) continue
            val v = value(r, s) ?: continue
            val thr = threshold(ctx, r)
            if (v < thr) { last.remove(r.key); continue }      // weer normaal: de volgende overschrijding meldt meteen
            if ((last[r.key] ?: 0L).let { it != 0L && now - it < COOLDOWN_MS }) continue
            last[r.key] = now
            post(ctx, r.key, 10 + i, ctx.getString(r.message, v.toInt(), thr))
        }
        AppAlerts.tick(ctx)
    }

    /** Toont een melding op het kanaal van deze soort (elke soort heeft een eigen geluid); [app] opent de pagina van die app. */
    fun post(ctx: Context, kind: String, id: Int, title: String, app: String? = null) {
        val intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (app != null) intent.putExtra("app", app)
        val open = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val channel = AlertSounds.channel(ctx, kind)
        ctx.getSystemService(NotificationManager::class.java).notify(
            id, Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title).setStyle(Notification.BigTextStyle().bigText(title)).setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    /** Naam van een soort melding (ook de naam van het meldingskanaal in Android). */
    fun name(ctx: Context, kind: String): String =
        ctx.getString(if (kind == "applimit") R.string.alert_applimits else rule(kind).label)
}

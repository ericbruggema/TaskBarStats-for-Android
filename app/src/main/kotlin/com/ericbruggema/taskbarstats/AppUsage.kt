package com.ericbruggema.taskbarstats

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import java.net.InetAddress

/** Alles wat er over één app te weten valt, voor de app-pagina, de sorteerbare lijst en de meldingen per app. Draait op een achtergrondthread. */
object AppUsage {
    /** Verkeer van één app over een periode, uitgesplitst naar netwerk en voor-/achtergrond. */
    class Net {
        var wifiRx = 0L; var wifiTx = 0L; var mobRx = 0L; var mobTx = 0L; var fg = 0L; var bg = 0L
        val rx get() = wifiRx + mobRx
        val tx get() = wifiTx + mobTx
        val total get() = rx + tx
    }

    private val types = listOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)

    /** Verkeer per uid vanaf [from] tot nu. */
    fun byUid(ctx: Context, from: Long): Map<Int, Net> {
        val nsm = ctx.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val out = HashMap<Int, Net>()
        for (type in types) try {
            val st = nsm.querySummary(type, null, from, System.currentTimeMillis())
            val b = NetworkStats.Bucket()
            while (st.hasNextBucket()) {
                st.getNextBucket(b)
                val n = out.getOrPut(b.uid) { Net() }
                if (type == ConnectivityManager.TYPE_WIFI) { n.wifiRx += b.rxBytes; n.wifiTx += b.txBytes }
                else { n.mobRx += b.rxBytes; n.mobTx += b.txBytes }
                if (b.state == NetworkStats.Bucket.STATE_FOREGROUND) n.fg += b.rxBytes + b.txBytes else n.bg += b.rxBytes + b.txBytes
            }
            st.close()
        } catch (ex: Exception) { AppLog.swallow("usage", ex) }
        return out
    }

    class Period(val start: Long, val rx: Long, val tx: Long) { val total get() = rx + tx }
    /** [periods] = per dag (of per week bij 30 dagen), nieuwste eerst; [lastActive] = einde van het laatste blok met verkeer. */
    class History(val periods: List<Period>, val lastActive: Long?)

    fun history(ctx: Context, uid: Int, days: Int): History {
        val nsm = ctx.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val step = if (days > 7) 7 else 1
        val count = if (days <= 1) 1 else (days + step - 1) / step
        val starts = LongArray(count) { AppData.dayStart((it + 1) * step - 1) }
        val rx = LongArray(count); val tx = LongArray(count)
        var last = 0L
        for (type in types) try {
            val st = nsm.queryDetailsForUid(type, null, starts.last(), System.currentTimeMillis(), uid)
            val b = NetworkStats.Bucket()
            while (st.hasNextBucket()) {
                st.getNextBucket(b)
                if (b.rxBytes + b.txBytes <= 0) continue
                if (b.endTimeStamp > last) last = b.endTimeStamp
                val i = starts.indexOfFirst { b.startTimeStamp >= it }.let { if (it < 0) count - 1 else it }
                rx[i] += b.rxBytes; tx[i] += b.txBytes
            }
            st.close()
        } catch (ex: Exception) { AppLog.swallow("usage", ex) }
        return History(List(count) { Period(starts[it], rx[it], tx[it]) }, if (last == 0L) null else minOf(last, System.currentTimeMillis()))
    }

    // --- Live snelheid per app (Shizuku) ---

    /** uid -> (ontvangen, verzonden) bytes sinds het opstarten; null zonder Shizuku. */
    fun counters(): Map<Int, LongArray>? {
        val text = ShizukuCpu.query(1)?.takeIf { it.isNotBlank() } ?: return null
        return text.lines().mapNotNull {
            val c = it.split(' ')
            if (c.size < 3) null else (c[0].toIntOrNull() ?: return@mapNotNull null) to longArrayOf(c[1].toLongOrNull() ?: 0L, c[2].toLongOrNull() ?: 0L)
        }.toMap()
    }

    // --- Accu per app (Shizuku, schattingen van Android sinds de laatste volle lading) ---

    class Battery(var mah: Float = 0f, var wakeups: Int = 0, var wakelockMs: Long = 0)
    class BatteryReport(val capacityMah: Float, val byUid: Map<Int, Battery>)

    fun battery(): BatteryReport? {
        val text = ShizukuCpu.query(2)?.takeIf { it.isNotBlank() } ?: return null
        var capacity = 0f
        val map = HashMap<Int, Battery>()
        for (line in text.lineSequence()) {
            val c = line.split(',')
            if (c.size < 5) continue
            if (c[3] == "pws") { capacity = c[4].toFloatOrNull() ?: 0f; continue }
            val uid = c[1].toIntOrNull() ?: continue
            val b = map.getOrPut(uid) { Battery() }
            when (c[3]) {
                "pwi" -> if (c.size > 5 && c[4] == "uid") b.mah = c[5].toFloatOrNull() ?: 0f
                "wua" -> b.wakeups += c.last().toIntOrNull() ?: 0
                // ...,naam,<volledig>,f,...,<gedeeltelijk>,p,...: het getal vóór "p" is de tijd in ms
                "wl" -> { val i = c.indexOf("p"); if (i > 0) b.wakelockMs += c[i - 1].toLongOrNull() ?: 0L }
            }
        }
        return BatteryReport(capacity, map)
    }

    /** Toestand van de accu zelf; Android geeft die aan elke app. */
    class BatteryNow(val level: Int, val tempC: Float, val volts: Float, val charging: Boolean, val health: Int)

    fun batteryNow(ctx: Context): BatteryNow? {
        val i = ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        return BatteryNow(
            i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale,
            i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f,
            i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1000f,
            i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            i.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN),
        )
    }

    // --- Open verbindingen (Shizuku) ---

    class Conn(val proto: String, val address: String, val port: Int, val state: String)

    fun connections(uid: Int): List<Conn>? {
        val text = ShizukuCpu.query(3, uid.toString()) ?: return null
        return text.lines().mapNotNull { parseConn(it) }.distinctBy { "${it.proto} ${it.address} ${it.port}" }
            .sortedBy { if (it.state == "ESTABLISHED") 0 else 1 }
    }

    private val tcpStates = mapOf("01" to "ESTABLISHED", "02" to "SYN_SENT", "03" to "SYN_RECV", "04" to "FIN_WAIT1", "05" to "FIN_WAIT2",
        "06" to "TIME_WAIT", "08" to "CLOSE_WAIT", "09" to "LAST_ACK", "0A" to "LISTEN", "0B" to "CLOSING")

    private fun parseConn(line: String): Conn? {
        val c = line.split('\t')
        if (c.size < 3) return null
        val hex = c[1].substringBefore(':')
        val port = c[1].substringAfter(':').toIntOrNull(16) ?: return null
        if (port == 0 || hex.all { it == '0' }) return null   // luistert alleen, geen tegenpartij
        // /proc/net schrijft elk blok van 32 bits in omgekeerde bytevolgorde
        val bytes = try {
            hex.chunked(8).flatMap { word -> word.chunked(2).reversed() }.map { it.toInt(16).toByte() }.toByteArray()
        } catch (_: NumberFormatException) { return null }
        if (bytes.size != 4 && bytes.size != 16) return null
        val address = InetAddress.getByAddress(bytes)
        if (address.isLoopbackAddress || address.isAnyLocalAddress) return null
        val tcp = c[0].startsWith("tcp")
        return Conn(if (tcp) "TCP" else "UDP", address.hostAddress ?: return null, port, if (tcp) tcpStates[c[2]] ?: "" else "")
    }

    /** Omgekeerde naamopzoeking; alleen op verzoek van de gebruiker, want dit gaat naar de DNS-server. Vaak niet de echte sitenaam. */
    fun hostName(address: String): String? = try {
        val name = InetAddress.getByName(address).canonicalHostName
        name.takeIf { it != address }
    } catch (_: Exception) { null }

    // --- Processen en services ---

    fun services(pkg: String): List<String> = ShizukuCpu.query(4, pkg).orEmpty().lines().filter { it.isNotBlank() }
        .map { it.substringAfter("$pkg/").substringBefore('}').substringBefore(' ') }.filter { it.isNotBlank() }.distinct()

    fun backgroundRestricted(pkg: String): Boolean? = ShizukuCpu.query(5, pkg)?.let { it.contains("RUN_ANY_IN_BACKGROUND: ignore") || it.contains("RUN_ANY_IN_BACKGROUND: deny") }
}

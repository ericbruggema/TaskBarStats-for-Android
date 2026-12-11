package com.ericbruggema.taskbarstats

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** De app waarvan de pagina open staat (pakketnaam), of null. */
internal var appPage by mutableStateOf<String?>(null)

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = CMem, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        content()
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = Dim, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = Fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun Small(text: String) = Text(text, color = Dim, fontSize = 12.sp)

/** Alles over één app op één pagina: bediening, dataverbruik, processen, accu, opslag, verbindingen en een datalimiet. */
@Composable
internal fun AppPage(pkg: String) {
    val ctx = LocalContext.current
    val ai = remember(pkg) { try { ctx.packageManager.getApplicationInfo(pkg, 0) } catch (_: Exception) { null } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", color = Fg, fontSize = 30.sp, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { appPage = null }.padding(horizontal = 16.dp, vertical = 2.dp))
            if (ai != null) AppIconImage(pkg, 40)
            Column(Modifier.padding(start = 12.dp)) {
                Text(ai?.let { appLabel(ctx, it) } ?: pkg, color = Fg, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                val system = ai != null && ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
                Text(if (system) "$pkg  ·  ${stringResource(R.string.system_word)}" else pkg, color = Dim, fontSize = 12.sp, maxLines = 1)
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 10.dp, end = 16.dp, bottom = PAGE_BOTTOM),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (ai == null) { Hint(stringResource(R.string.empty_list)); return@Column }
            val shizuku = ShizukuCpu.state == ShizukuCpu.State.ACTIVE
            Controls(pkg, shizuku)
            DataUse(ai.uid, shizuku)
            if (shizuku) { Running(pkg); BatteryUse(ai.uid); Connections(ai.uid) }
            Storage(pkg)
            DataLimit(pkg)
        }
    }
}

// ---------- bediening ----------

@Composable
private fun Toggle(label: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Switch(checked = on, enabled = enabled, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = CTemp, checkedThumbColor = Bg))
    }
}

@Composable
private fun Controls(pkg: String, shizuku: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var unlocked by remember(pkg) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    var restrictTick by remember { mutableIntStateOf(0) }
    val protection = remember(pkg) { Firewall.protection(ctx, pkg) }
    @Suppress("UNUSED_EXPRESSION") Firewall.version
    val flags = Firewall.get(ctx, pkg)
    val restricted by produceState<Boolean?>(null, pkg, restrictTick, shizuku) {
        value = withContext(Dispatchers.IO) { if (shizuku) AppUsage.backgroundRestricted(pkg) else null }
    }

    fun toast(id: Int) = Toast.makeText(ctx, id, Toast.LENGTH_LONG).show()
    fun setBlock(newFlags: Int) {
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { Firewall.set(ctx, pkg, newFlags) }
            busy = false
            if (!ok) toast(R.string.ctl_failed)
        }
    }

    if (!shizuku) ShizukuNeeded()
    Section(stringResource(R.string.app_controls)) {
        // al geblokkeerde of beperkte apps blijven altijd terug te zetten
        val allowed = protection == Firewall.NORMAL || (protection == Firewall.SYSTEM && (unlocked || flags != 0 || restricted == true))
        if (shizuku && protection == Firewall.LOCKED) Text(stringResource(R.string.ctl_locked), color = Dim, fontSize = 14.sp)
        else if (shizuku && !allowed) {
            Text(stringResource(R.string.ctl_system_warn), color = CTemp, fontSize = 14.sp)
            Btn(stringResource(R.string.ctl_unlock), accent = false) { unlocked = true }
        } else if (shizuku) {
            Toggle(stringResource(R.string.ctl_block_wifi), flags and Firewall.WIFI != 0, !busy) { setBlock(if (it) flags or Firewall.WIFI else flags and Firewall.WIFI.inv()) }
            Toggle(stringResource(R.string.ctl_block_mobile), flags and Firewall.MOBILE != 0, !busy) { setBlock(if (it) flags or Firewall.MOBILE else flags and Firewall.MOBILE.inv()) }
            if (flags == Firewall.WIFI || flags == Firewall.MOBILE) Text(stringResource(R.string.ctl_split_note), color = CTemp, fontSize = 13.sp)
            Small(stringResource(R.string.ctl_block_note))
            Toggle(stringResource(R.string.ctl_restrict), restricted == true, !busy && restricted != null) { on ->
                busy = true
                scope.launch {
                    val rc = withContext(Dispatchers.IO) { ShizukuCpu.runAction(if (on) 6 else 7, pkg) }
                    busy = false; restrictTick++
                    if (rc != 0) toast(R.string.d_failed)
                }
            }
            Small(stringResource(R.string.ctl_restrict_hint))
            if (confirmStop) {
                Text(stringResource(R.string.d_confirm_force, pkg), color = CTemp, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn(stringResource(R.string.d_yes)) {
                        confirmStop = false
                        scope.launch { val rc = withContext(Dispatchers.IO) { ShizukuCpu.runAction(1, pkg) }; toast(if (rc == 0) R.string.d_done else R.string.d_failed) }
                    }
                    Btn(stringResource(R.string.d_cancel), accent = false) { confirmStop = false }
                }
            } else Btn(stringResource(R.string.d_force_stop), accent = false) { confirmStop = true }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(stringResource(R.string.d_app_info), accent = false) { openAppInfo(ctx, pkg) }
            ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { launch ->
                Btn(stringResource(R.string.app_open), accent = false) { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }
}

// ---------- dataverbruik ----------

private class Usage(val net: AppUsage.Net, val history: AppUsage.History)

@Composable
private fun DataUse(uid: Int, shizuku: Boolean) {
    val ctx = LocalContext.current
    var days by remember { mutableIntStateOf(7) }
    if (!AppData.hasUsageAccess(ctx)) {
        @Suppress("UNUSED_EXPRESSION") resumeTick
        NeedCard(stringResource(R.string.perm_usage_name), stringResource(R.string.need_usage), stringResource(R.string.btn_open_settings)) { ctx.startActivity(AppData.usageIntent(ctx)) }
        return
    }
    Section(stringResource(R.string.apps_data)) {
        if (shizuku) LiveSpeed(uid)
        Chips(listOf(stringResource(R.string.range_today), stringResource(R.string.range_7), stringResource(R.string.range_30)),
            when (days) { 1 -> 0; 7 -> 1; else -> 2 }) { days = listOf(1, 7, 30)[it] }
        Loaded("net$uid/$days", 0, { Usage(AppUsage.byUid(it, AppData.dayStart(days - 1))[uid] ?: AppUsage.Net(), AppUsage.history(it, uid, days)) }) { u ->
            val n = u.net
            Text(Fmt.bytes(n.total), color = Fg, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
            Line(stringResource(R.string.conn_wifi), "↓ ${Fmt.bytes(n.wifiRx)}  ↑ ${Fmt.bytes(n.wifiTx)}")
            Line(stringResource(R.string.mobile_word), "↓ ${Fmt.bytes(n.mobRx)}  ↑ ${Fmt.bytes(n.mobTx)}")
            Line(stringResource(R.string.net_fg), Fmt.bytes(n.fg))
            Line(stringResource(R.string.net_bg), Fmt.bytes(n.bg))
            Line(stringResource(R.string.net_last), u.history.lastActive?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) } ?: stringResource(R.string.net_none))
            if (u.history.periods.size > 1) {
                val max = u.history.periods.maxOf { it.total }.coerceAtLeast(1).toFloat()
                val day = SimpleDateFormat("EEE d MMM", Locale.getDefault())
                for (p in u.history.periods) {
                    val name = day.format(Date(p.start))
                    Line(if (days > 7) stringResource(R.string.week_of, name) else name, "↓ ${Fmt.bytes(p.rx)}  ↑ ${Fmt.bytes(p.tx)}")
                    Bar(p.total / max, CNet)
                }
            }
        }
    }
}

/** Snelheid van deze app, uit de tellers van de kernel (elke 2 s). */
@Composable
private fun LiveSpeed(uid: Int) {
    val speed by produceState<Pair<Float, Float>?>(null, uid) {
        var before: LongArray? = null
        var at = 0L
        while (true) {
            val now = withContext(Dispatchers.IO) { AppUsage.counters()?.let { it[uid] ?: longArrayOf(0, 0) } } ?: break
            val t = android.os.SystemClock.elapsedRealtime()
            before?.let { b ->
                val s = (t - at) / 1000f
                value = ((now[0] - b[0]).coerceAtLeast(0) / s) to ((now[1] - b[1]).coerceAtLeast(0) / s)
            }
            before = now; at = t
            delay(2000)
        }
    }
    val v = speed ?: return
    Line(stringResource(R.string.live_speed), "↓ ${Fmt.rate(v.first)}  ↑ ${Fmt.rate(v.second)}")
}

// ---------- processen en accu ----------

private class Proc(val p: AppData.Proc, val age: Long?)
private class RunningState(val procs: List<Proc>, val services: List<String>)

@Composable
private fun Running(pkg: String) {
    var sel by remember { mutableStateOf<AppData.Proc?>(null) }
    var allServices by remember(pkg) { mutableStateOf(false) }
    Section(stringResource(R.string.running_section)) {
        Loaded("run$pkg", 5000, { c: Context ->
            val own = AppData.processes(c).orEmpty().filter { it.pkg == pkg }
            RunningState(own.map { Proc(it, AppData.processDetail(it.pid)?.values?.get("age")?.toLongOrNull()) }, AppUsage.services(pkg))
        }) { state ->
            val cores = Runtime.getRuntime().availableProcessors()
            if (state.procs.isEmpty()) Small(stringResource(R.string.running_none))
            for (r in state.procs) Column(Modifier.fillMaxWidth().clickable { sel = r.p }.padding(vertical = 2.dp)) {
                Line(r.p.name.removePrefix(pkg).ifEmpty { pkg.substringAfterLast('.') }, String.format(Locale.US, "%.1f%%  ·  %s", r.p.cpu / cores, Fmt.bytes(r.p.rssKb * 1024)))
                r.age?.let { Small(stringResource(R.string.running_for, uptimeText(it * 1000))) }
            }
            if (state.services.isNotEmpty()) {
                Small(stringResource(R.string.running_services))
                for (s in if (allServices) state.services else state.services.take(6)) Text(s.substringAfterLast('.'), color = Fg, fontSize = 13.sp)
                // grote apps hebben tientallen diensten: eerst zes, de rest op aanvraag
                if (state.services.size > 6) Text(
                    if (allServices) "\u25B2" else "+ ${state.services.size - 6}  \u25BC", color = CMem, fontSize = 14.sp,
                    modifier = Modifier.clickable { allServices = !allServices }.padding(vertical = 8.dp, horizontal = 4.dp))
            }
        }
        val restarts = AppAlerts.restartCount(pkg)
        if (restarts > 0) Text(stringResource(R.string.restarts, restarts), color = CTemp, fontSize = 13.sp)
    }
    sel?.let { ProcessDialog(it) { sel = null } }
}

@Composable
private fun BatteryUse(uid: Int) {
    Section(stringResource(R.string.sort_batt)) {
        Loaded("batt$uid", 0, { AppUsage.battery() }) { report ->
            val b = report?.byUid?.get(uid)
            if (report == null || b == null) Small(stringResource(R.string.batt_none))
            else {
                val share = if (report.capacityMah > 0) b.mah * 100 / report.capacityMah else 0f
                Line(stringResource(R.string.batt_used), String.format(Locale.US, "%.1f mAh (%.1f%%)", b.mah, share))
                Line(stringResource(R.string.batt_wakeups), b.wakeups.toString())
                Line(stringResource(R.string.batt_wakelock), uptimeText(b.wakelockMs))
                Small(stringResource(R.string.batt_estimate_note))
            }
        }
    }
}

// ---------- verbindingen ----------

@Composable
private fun Connections(uid: Int) {
    val scope = rememberCoroutineScope()
    var names by remember(uid) { mutableStateOf<Map<String, String>>(emptyMap()) }
    Section(stringResource(R.string.conn_section)) {
        Loaded("conn$uid", 5000, { AppUsage.connections(uid).orEmpty() }) { list ->
            if (list.isEmpty()) Small(stringResource(R.string.conn_none))
            for (c in list.take(25)) Column {
                Line(names[c.address] ?: c.address, "${c.proto} ${c.port}")
                if (c.state.isNotEmpty()) Small(c.state)
            }
            if (list.isNotEmpty()) {
                Btn(stringResource(R.string.conn_lookup), accent = false) {
                    scope.launch {
                        names = names + withContext(Dispatchers.IO) {
                            list.take(25).map { it.address }.distinct().mapNotNull { a -> AppUsage.hostName(a)?.let { a to it } }.toMap()
                        }
                    }
                }
                Small(stringResource(R.string.conn_note))
            }
        }
    }
}

// ---------- opslag en limiet ----------

private class Space(val size: AppData.Sized?, val screenMs: Long)

@Composable
private fun Storage(pkg: String) {
    val ctx = LocalContext.current
    if (!AppData.hasUsageAccess(ctx)) return
    Section(stringResource(R.string.storage_section)) {
        Loaded("space$pkg", 0, { Space(AppData.storageOf(it, pkg), AppData.screenTime(it, pkg, 7)) }) { s ->
            s.size?.let {
                Line(stringResource(R.string.stor_total), Fmt.bytes(it.bytes))
                Line(stringResource(R.string.stor_app), Fmt.bytes(it.app))
                Line(stringResource(R.string.stor_data), Fmt.bytes(it.data))
                Line(stringResource(R.string.stor_cache), Fmt.bytes(it.cache))
            }
            Line(stringResource(R.string.screen_time), fmtDur(s.screenMs))
        }
    }
}

@Composable
private fun DataLimit(pkg: String) {
    val ctx = LocalContext.current
    var limit by remember(pkg) { mutableIntStateOf(AppAlerts.limits(ctx)[pkg] ?: 0) }
    val choices = listOf(0, 50, 100, 500, 1024, 5120)
    Section(stringResource(R.string.limit_section)) {
        Small(stringResource(R.string.limit_hint))
        Chips(choices.map { if (it == 0) stringResource(R.string.set_off) else if (it >= 1024) "${it / 1024} GB" else "$it MB" }, choices.indexOf(limit)) {
            limit = choices[it]
            AppAlerts.setLimit(ctx, pkg, limit)
            if (limit > 0 && !MonitorService.running) MonitorService.start(ctx)
        }
    }
}

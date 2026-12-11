package com.ericbruggema.taskbarstats

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Eén app in de sorteerbare lijst: [value] bepaalt de volgorde en de balk, [text] is wat er rechts staat. */
internal class AppEntry(val pkg: String, val label: String, val system: Boolean, val value: Double, val text: String)

internal const val SORT_DATA = 0
internal const val SORT_BG = 1
internal const val SORT_CPU = 2
internal const val SORT_MEM = 3
internal const val SORT_BATTERY = 4
internal const val SORT_STORAGE = 5
internal const val SORT_SCREEN = 6

private val labels = ConcurrentHashMap<String, String>()
private val icons = ConcurrentHashMap<String, ImageBitmap>()

internal fun appLabel(ctx: Context, ai: ApplicationInfo): String = labels.getOrPut(ai.packageName) { ai.loadLabel(ctx.packageManager).toString() }

@Composable
internal fun AppIconImage(pkg: String, size: Int = 36) {
    val ctx = LocalContext.current
    // altijd opnieuw zetten bij een ander pakket: na een andere sortering wordt deze plek voor een andere app hergebruikt
    val icon by produceState(icons[pkg], pkg) {
        value = icons[pkg] ?: withContext(Dispatchers.IO) {
            try { ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap().also { icons[pkg] = it } }
            catch (ex: Exception) { AppLog.swallow("icon", ex); null }
        }
    }
    val i = icon
    if (i != null) Image(i, null, Modifier.size(size.dp))
    else androidx.compose.foundation.layout.Box(Modifier.size(size.dp).clip(RoundedCornerShape(8.dp)).background(Fg.copy(alpha = 0.12f)))
}

internal fun sortNeedsShizuku(sort: Int) = sort == SORT_CPU || sort == SORT_MEM || sort == SORT_BATTERY

/** De apps met hun waarde voor de gekozen sortering; null = Shizuku is nodig en niet verbonden. */
private fun load(ctx: Context, sort: Int, days: Int): List<AppEntry>? {
    val pm = ctx.packageManager
    val apps = pm.getInstalledApplications(0)
    fun entry(ai: ApplicationInfo, value: Double, text: String) =
        AppEntry(ai.packageName, appLabel(ctx, ai), ai.flags and ApplicationInfo.FLAG_SYSTEM != 0, value, text)
    // meerdere pakketten kunnen één uid delen: dan telt de eerste
    fun byUid() = apps.groupBy { it.uid }.mapValues { e -> e.value.minByOrNull { it.packageName.length }!! }
    val byName = apps.associateBy { it.packageName }
    val out: List<AppEntry> = when (sort) {
        SORT_DATA, SORT_BG -> {
            val usage = AppUsage.byUid(ctx, AppData.dayStart(days - 1))
            val owners = byUid()
            usage.mapNotNull { (uid, n) ->
                val ai = owners[uid] ?: return@mapNotNull null
                val v = if (sort == SORT_BG) n.bg else n.total
                entry(ai, v.toDouble(), if (sort == SORT_BG) Fmt.bytes(v) else "↓ ${Fmt.bytes(n.rx)}  ↑ ${Fmt.bytes(n.tx)}")
            }
        }
        SORT_CPU, SORT_MEM -> {
            val procs = AppData.processes(ctx) ?: return null
            val cores = Runtime.getRuntime().availableProcessors()
            procs.filter { it.pkg != null }.groupBy { it.pkg!! }.mapNotNull { (pkg, list) ->
                val ai = byName[pkg] ?: return@mapNotNull null
                if (sort == SORT_CPU) {
                    val cpu = list.sumOf { it.cpu.toDouble() } / cores
                    entry(ai, cpu, String.format(Locale.US, "%.1f%%", cpu))
                } else {
                    val bytes = list.sumOf { it.rssKb } * 1024
                    entry(ai, bytes.toDouble(), Fmt.bytes(bytes))
                }
            }
        }
        SORT_BATTERY -> {
            val report = AppUsage.battery() ?: return null
            val owners = byUid()
            report.byUid.mapNotNull { (uid, b) ->
                val ai = owners[uid] ?: return@mapNotNull null
                entry(ai, b.mah.toDouble(), String.format(Locale.US, "%.1f mAh", b.mah))
            }
        }
        SORT_STORAGE -> AppData.storage(ctx).mapNotNull { s -> byName[s.pkg]?.let { entry(it, s.bytes.toDouble(), Fmt.bytes(s.bytes)) } }
        else -> AppData.mostUsed(ctx, days).mapNotNull { u -> byName[u.pkg]?.let { entry(it, u.ms.toDouble(), fmtDur(u.ms)) } }
    }
    return out.filter { it.value > 0 }.sortedByDescending { it.value }
}

/** Apps → Alle apps: sorteren op wat je wilt weten; tik op een app voor zijn eigen pagina. */
@Composable
internal fun AllApps() {
    val ctx = LocalContext.current
    var sort by remember { mutableIntStateOf(appSort) }
    var days by remember { mutableIntStateOf(1) }
    var system by remember { mutableIntStateOf(0) }
    BlockedCard()
    Chips(listOf(R.string.sort_data, R.string.sort_bg, R.string.sort_cpu, R.string.sort_mem, R.string.sort_batt, R.string.sort_storage, R.string.sort_screen).map { stringResource(it) }, sort) { sort = it; appSort = it }
    if (sort == SORT_DATA || sort == SORT_BG || sort == SORT_SCREEN)
        Chips(listOf(stringResource(R.string.range_today), stringResource(R.string.range_7), stringResource(R.string.range_30)),
            when (days) { 1 -> 0; 7 -> 1; else -> 2 }) { days = listOf(1, 7, 30)[it] }
    Chips(listOf(stringResource(R.string.autostart_user), stringResource(R.string.autostart_all)), system) { system = it }
    if (!sortNeedsShizuku(sort) && !AppData.hasUsageAccess(ctx)) {
        @Suppress("UNUSED_EXPRESSION") resumeTick
        NeedCard(stringResource(R.string.perm_usage_name), stringResource(R.string.need_usage), stringResource(R.string.btn_open_settings)) {
            ctx.startActivity(AppData.usageIntent(ctx))
        }
        return
    }
    if (sort == SORT_BATTERY) BatteryCard()
    // CPU en geheugen veranderen snel; de rest hoeft niet steeds opnieuw
    Loaded("all$sort/$days/${ShizukuCpu.state}", if (sort == SORT_CPU || sort == SORT_MEM) 4000 else 0, { load(it, sort, days) }) { rows ->
        if (rows == null) ShizukuNeeded()
        else {
            val shown = rows.filter { system == 1 || !it.system }.take(60)
            if (shown.isEmpty()) Hint(stringResource(R.string.empty_list))
            else Hint(stringResource(R.string.apps_tap))
            val max = shown.maxOfOrNull { it.value } ?: 1.0
            for (e in shown) AppRow(e, (e.value / max).toFloat())
        }
    }
}

/** Onthoudt de gekozen sortering als je van een app-pagina terugkomt. */
private var appSort = SORT_DATA

@Composable
private fun AppRow(e: AppEntry, frac: Float) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_EXPRESSION") Firewall.version
    val blocked = Firewall.get(ctx, e.pkg) != 0
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).clickable { appPage = e.pkg }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconImage(e.pkg)
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(e.label, color = Fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f))
                Text(e.text, color = Dim, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
            }
            if (blocked) Text(stringResource(R.string.app_blocked), color = CTemp, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Bar(frac, CNet)
        }
    }
}

/** Overzicht van geblokkeerde apps met de noodknop "alles weer toestaan". */
@Composable
private fun BlockedCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    @Suppress("UNUSED_EXPRESSION") Firewall.version   // hier lezen, anders blijft de kaart staan na een wijziging
    val rules = Firewall.rules(ctx)
    if (rules.isEmpty()) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.fw_active, rules.size), color = CTemp, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        for (pkg in rules.keys.sorted()) {
            val name = remember(pkg) { try { appLabel(ctx, ctx.packageManager.getApplicationInfo(pkg, 0)) } catch (_: Exception) { pkg } }
            Text("• $name", color = Fg, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { appPage = pkg }.padding(vertical = 3.dp))
        }
        Btn(stringResource(R.string.fw_allow_all)) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Firewall.unblockAll(ctx) }
                if (!ok) Toast.makeText(ctx, R.string.ctl_need_shizuku, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** De accu zelf: niveau, temperatuur, spanning en conditie. */
@Composable
private fun BatteryCard() {
    Loaded("battnow", 5000, { AppUsage.batteryNow(it) }) { b ->
        if (b == null) return@Loaded
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.sort_batt), color = CDisk, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(Fmt.percent(b.level.toFloat()), color = Fg, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
            Text(String.format(Locale.US, "%.1f °C  ·  %.2f V", b.tempC, b.volts) + "  ·  " + stringResource(if (b.charging) R.string.batt_charging else R.string.batt_on_battery), color = Dim, fontSize = 13.sp)
            Text(stringResource(R.string.batt_health, stringResource(when (b.health) {
                BatteryManager.BATTERY_HEALTH_GOOD -> R.string.health_good
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> R.string.health_overheat
                BatteryManager.BATTERY_HEALTH_DEAD, BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE, BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> R.string.health_bad
                else -> R.string.health_unknown
            })), color = Dim, fontSize = 13.sp)
            Text(stringResource(R.string.batt_estimate_note), color = Dim, fontSize = 12.sp)
        }
    }
}

/** Uitleg waarom Shizuku nodig is, met een knop naar de toestemmingen. */
@Composable
internal fun ShizukuNeeded() {
    val ctx = LocalContext.current
    val hint = stringResource(when (ShizukuCpu.state) {
        ShizukuCpu.State.NOT_INSTALLED -> R.string.shizuku_not_installed
        ShizukuCpu.State.NOT_RUNNING -> R.string.shizuku_not_running
        ShizukuCpu.State.NEEDS_PERMISSION -> R.string.shizuku_needs_permission
        else -> R.string.shizuku_connecting
    })
    NeedCard(stringResource(R.string.perm_shizuku_name), stringResource(R.string.ctl_need_shizuku) + "\n\n" + hint, stringResource(R.string.perm_open_tab)) {
        appPage = null
        (ctx as MainActivity).goToTab(PERMISSIONS_TAB)
    }
}

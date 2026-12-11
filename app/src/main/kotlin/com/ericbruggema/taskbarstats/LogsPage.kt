package com.ericbruggema.taskbarstats

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val CrashRed = Color(0xFFFF6B6B)

/** Instellingen > Over > Logs en crashrapporten: alles teruglezen, kopiëren, delen of als zip bewaren. */
@Composable
internal fun LogsPage() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<AppLog.LogFile?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) { AppLog.clearPending() }   // wie de pagina opent, heeft de melding gezien
    val files = remember(tick) { AppLog.files() }

    val savedMsg = stringResource(R.string.logs_saved)
    val failedMsg = stringResource(R.string.logs_save_failed)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val out = ctx.contentResolver.openOutputStream(uri) ?: throw java.io.IOException("no output stream")
            out.use { AppLog.exportZip(it) }
            Toast.makeText(ctx, savedMsg, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            AppLog.report("logs", "Saving the logs as zip failed", e)
            Toast.makeText(ctx, failedMsg, Toast.LENGTH_LONG).show()
        }
    }
    val copiedMsg = stringResource(R.string.logs_copied)

    Page(stringResource(R.string.logs_title), back = SP_ABOUT) {
        SectionNote(stringResource(R.string.logs_intro))
        BtnCard(stringResource(R.string.logs_share), accent = true) { AppLog.shareZip(ctx) }
        BtnCard(stringResource(R.string.logs_save)) { save.launch("TaskBarStats-Android-logs-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + ".zip") }
        BtnCard(stringResource(R.string.logs_copy_diag)) { AppLog.copy(ctx, AppLog.diagnostics()); Toast.makeText(ctx, copiedMsg, Toast.LENGTH_SHORT).show() }
        if (files.any { it.isCrash }) BtnCard(stringResource(R.string.logs_delete), color = CrashRed) { confirmClear = true }
        SectionNote(stringResource(R.string.logs_where, AppLog.dir().path))
        if (files.isEmpty()) SectionNote(stringResource(R.string.logs_empty))
        files.forEach { f -> LogRow(f) { open = f } }
    }

    open?.let { f -> LogViewer(f) { open = null } }
    if (confirmClear) AlertDialog(
        containerColor = Card, titleContentColor = Fg, textContentColor = Dim,
        onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.logs_delete)) },
        text = { Text(stringResource(R.string.logs_delete_q)) },
        confirmButton = { TextButton(colors = ButtonDefaults.textButtonColors(contentColor = CrashRed), onClick = { AppLog.clearCrashes(); confirmClear = false; tick++ }) { Text(stringResource(R.string.logs_delete)) } },
        dismissButton = { TextButton(colors = ButtonDefaults.textButtonColors(contentColor = Fg), onClick = { confirmClear = false }) { Text(stringResource(R.string.logs_close)) } },
    )
}

@Composable
private fun LogRow(f: AppLog.LogFile, onClick: () -> Unit) {
    val kb = f.file.length() / 1024
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).clickable { onClick() }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(f.name.removePrefix("crash-").removeSuffix(".txt"), color = if (f.isCrash) CrashRed else Fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(f.file.lastModified())) + " · " + (if (kb < 1) f.file.length().toString() + " B" else "$kb KB"), color = Dim, fontSize = 13.sp)
        }
        Text("›", color = Dim, fontSize = 22.sp, modifier = Modifier.padding(start = 10.dp))
    }
}

/** De inhoud van één bestand, met kopiëren en delen. */
@Composable
private fun LogViewer(f: AppLog.LogFile, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val text = remember(f) { AppLog.read(f.file) }
    val copied = stringResource(R.string.logs_copied)
    AlertDialog(
        containerColor = Card, titleContentColor = Fg, textContentColor = Fg,
        onDismissRequest = onClose,
        title = { Text(f.name, fontSize = 15.sp) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    text.ifEmpty { stringResource(R.string.logs_empty) },
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(colors = ButtonDefaults.textButtonColors(contentColor = CMem), onClick = { AppLog.copy(ctx, text); Toast.makeText(ctx, copied, Toast.LENGTH_SHORT).show() }) { Text(stringResource(R.string.logs_view_copy)) }
                TextButton(colors = ButtonDefaults.textButtonColors(contentColor = CMem), onClick = { AppLog.shareText(ctx, f.name, text) }) { Text(stringResource(R.string.logs_view_share)) }
            }
        },
        dismissButton = { TextButton(colors = ButtonDefaults.textButtonColors(contentColor = Fg), onClick = onClose) { Text(stringResource(R.string.logs_close)) } },
    )
}

/** Meldt bij het openen van de app dat de vorige keer een crash was, met een knop naar het crashrapport. */
@Composable
internal fun CrashNotice() {
    if (AppLog.pendingCrash == null) return
    AlertDialog(
        containerColor = Card, titleContentColor = Fg, textContentColor = Dim,
        onDismissRequest = { AppLog.clearPending() },
        title = { Text(stringResource(R.string.crash_title)) },
        text = { Text(stringResource(R.string.crash_text)) },
        confirmButton = { TextButton(colors = ButtonDefaults.textButtonColors(contentColor = CMem), onClick = { AppLog.clearPending(); currentTab = TAB_SETTINGS; settingsPage = SP_LOGS }) { Text(stringResource(R.string.crash_view)) } },
        dismissButton = { TextButton(colors = ButtonDefaults.textButtonColors(contentColor = Fg), onClick = { AppLog.clearPending() }) { Text(stringResource(R.string.logs_close)) } },
    )
}

package com.ericbruggema.taskbarstats

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns

/**
 * Een eigen geluid per soort melding. Sinds Android 8 hoort het geluid bij het meldingskanaal en kun je het daarna niet
 * meer wijzigen: daarom krijgt elke combinatie van soort en geluid een eigen kanaal, en ruimen we het oude op.
 */
object AlertSounds {
    const val DEFAULT = ""
    const val SILENT = "silent"

    fun get(ctx: Context, kind: String): String = StatusBarOverlay.prefs(ctx).getString("alert_${kind}_sound", DEFAULT) ?: DEFAULT

    fun set(ctx: Context, kind: String, value: String) {
        StatusBarOverlay.prefs(ctx).edit().putString("alert_${kind}_sound", value).apply()
        channel(ctx, kind)
    }

    /** Het kanaal voor deze soort met het gekozen geluid; maakt het aan als het nog niet bestaat. */
    fun channel(ctx: Context, kind: String): String {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val sound = get(ctx, kind)
        val prefix = "alert_${kind}_"
        val id = prefix + sound.hashCode()
        nm.deleteNotificationChannel("alerts")   // het ene gezamenlijke kanaal van oudere versies
        for (c in nm.notificationChannels) if (c.id.startsWith(prefix) && c.id != id) nm.deleteNotificationChannel(c.id)
        val channel = NotificationChannel(id, Alerts.name(ctx, kind), NotificationManager.IMPORTANCE_HIGH)
        if (sound == SILENT) channel.setSound(null, null)
        else if (sound != DEFAULT) channel.setSound(
            Uri.parse(sound),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        )
        nm.createNotificationChannel(channel)
        return id
    }

    /** Naam van het gekozen geluid voor op het scherm. */
    fun title(ctx: Context, kind: String): String {
        val sound = get(ctx, kind)
        if (sound == DEFAULT) return ctx.getString(R.string.sound_default)
        if (sound == SILENT) return ctx.getString(R.string.sound_silent)
        return try { RingtoneManager.getRingtone(ctx, Uri.parse(sound))?.getTitle(ctx) } catch (ex: Exception) { AppLog.swallow("sound", ex); null }
            ?: ctx.getString(R.string.sound_custom)
    }

    /** Eigen bestanden kunnen alleen vanaf Android 10 zonder opslagtoestemming bij de meldingsgeluiden worden gezet. */
    val canImport get() = Build.VERSION.SDK_INT >= 29

    /** Kopieert een gekozen audiobestand naar de meldingsgeluiden, zodat Android het ook mag afspelen. */
    fun import(ctx: Context, source: Uri): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val cr = ctx.contentResolver
            val name = cr.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "alert.mp3"
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, cr.getType(source) ?: "audio/mpeg")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Notifications/TaskBarStats")
                put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val target = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            cr.openInputStream(source)!!.use { input -> cr.openOutputStream(target)!!.use { input.copyTo(it) } }
            cr.update(target, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            target.toString()
        } catch (ex: Exception) { AppLog.swallow("sound", ex); null }
    }
}

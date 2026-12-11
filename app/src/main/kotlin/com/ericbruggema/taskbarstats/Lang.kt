package com.ericbruggema.taskbarstats

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Taal los van de systeemtaal. Vanaf Android 13 regelt het systeem dat zelf (ook zichtbaar bij de app-info);
 * daarvoor geven we elke activity en service een context met de gekozen taal en herstarten we de app na een wissel.
 */
object Lang {
    /** Leeg = de taal van het toestel. De namen staan in hun eigen taal. */
    val choices = listOf("" to "", "en" to "English", "nl" to "Nederlands", "de" to "Deutsch", "ar" to "العربية")

    fun get(ctx: Context): String =
        if (Build.VERSION.SDK_INT >= 33) ctx.getSystemService(LocaleManager::class.java).applicationLocales.let { if (it.isEmpty) "" else it[0].language }
        else ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("lang", "").orEmpty()

    fun set(activity: Activity, code: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            // Android maakt de schermen zelf opnieuw aan
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (code.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(code)
            return
        }
        activity.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("lang", code).commit()
        // ook de service, widgets en meldingen moeten de nieuwe taal krijgen: de app opnieuw starten
        val again = activity.packageManager.getLaunchIntentForPackage(activity.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(again)
        Runtime.getRuntime().exit(0)
    }

    /** Voor Android 12 en ouder: [base] met de gekozen taal en leesrichting. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val code = base.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("lang", "").orEmpty()
        val locale = if (code.isEmpty()) Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(code)
        Locale.setDefault(locale)
        if (code.isEmpty()) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}

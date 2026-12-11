package com.ericbruggema.taskbarstats

import android.app.Application

/** Laadt thema en lettertype zodra het proces start, ook als alleen de service of een widget draait (bijv. na een herstart). */
class TaskBarApp : Application() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)   // als eerste: ook fouten tijdens het laden hieronder, of in de service/widget zonder scherm, komen in het logboek
        Themes.load(this)
        Fonts.load(this)
    }
}

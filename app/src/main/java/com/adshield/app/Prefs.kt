package com.adshield.app

import android.content.Context

/** Pengaturan sederhana AdsGuard. */
object Prefs {
    private const val NAME = "adsguard_prefs"
    private const val KEY_AUTOSTART = "autostart"

    fun autoStart(context: Context): Boolean =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean(KEY_AUTOSTART, false)

    fun setAutoStart(context: Context, value: Boolean) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTOSTART, value).apply()
    }
}

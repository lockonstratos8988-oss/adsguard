package com.adshield.app

import android.content.Context

/** Daftar aplikasi yang dikecualikan dari filter (tidak lewat VPN lokal AdsGuard sama sekali). */
object Excluded {
    private const val PREFS = "adsguard_prefs"
    private const val KEY = "excluded_apps"

    fun get(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()) ?: emptySet()

    fun set(context: Context, packageName: String, excluded: Boolean) {
        // Salin dulu: set dari getStringSet tidak boleh diubah langsung.
        val next = HashSet(get(context))
        if (excluded) next.add(packageName) else next.remove(packageName)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY, next).apply()
    }
}

package com.adshield.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

/** Menyalakan filter iklan setelah hp menyala, kalau opsi "Mulai otomatis" aktif. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Prefs.autoStart(context)) return
        // Hanya kalau izin VPN sudah pernah disetujui, supaya tidak ada dialog yang perlu muncul.
        if (VpnService.prepare(context) != null) return
        try {
            context.startForegroundService(
                Intent(context, AdBlockVpnService::class.java).setAction(AdBlockVpnService.ACTION_START)
            )
        } catch (e: Exception) {
            // sistem atau pabrikan hp menolak, abaikan
        }
    }
}

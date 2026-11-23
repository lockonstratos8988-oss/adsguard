package com.adshield.app

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Ubin Pengaturan Cepat untuk menghidupkan/mematikan filter iklan dari panel notifikasi.
 * Tambahkan lewat panel Pengaturan Cepat > ikon pensil > seret ubin "AdsGuard".
 */
class FilterTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val running = AdBlockVpnService.running
        val paused = !running && AdBlockVpnService.pausedUntil > System.currentTimeMillis()
        render(running, paused)
    }

    override fun onClick() {
        super.onClick()
        val wasRunning = AdBlockVpnService.running
        if (wasRunning) {
            send(AdBlockVpnService.ACTION_STOP)
        } else {
            // Izin VPN belum pernah disetujui: butuh dialog, jadi buka aplikasinya.
            if (VpnService.prepare(this) != null) {
                openApp()
                return
            }
            send(AdBlockVpnService.ACTION_START) // juga melanjutkan dari jeda
        }
        render(!wasRunning, false)
    }

    private fun render(on: Boolean, paused: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "AdsGuard"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                on -> "Aktif"
                paused -> "Dijeda"
                else -> "Mati"
            }
        }
        tile.updateTile()
    }

    private fun send(action: String) {
        try {
            startForegroundService(Intent(this, AdBlockVpnService::class.java).setAction(action))
        } catch (e: Exception) {
            openApp()
        }
    }

    @Suppress("DEPRECATION")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            startActivityAndCollapse(intent)
        }
    }
}

package com.adshield.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private lateinit var vpnStatus: TextView
    private lateinit var popupStatus: TextView
    private lateinit var stats: TextView
    private lateinit var vpnButton: Button
    private lateinit var updateButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                startVpnService()
            } else {
                Toast.makeText(this, "Izin VPN ditolak, filter iklan tidak aktif", Toast.LENGTH_LONG).show()
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Upstream.load(applicationContext)
        setContentView(buildUi())

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    // ------------------------------------------------------------------ aksi

    private fun toggleVpn() {
        if (AdBlockVpnService.running) {
            startService(Intent(this, AdBlockVpnService::class.java).setAction(AdBlockVpnService.ACTION_STOP))
            return
        }
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermission.launch(prepare) // dialog persetujuan VPN, hanya muncul sekali
        } else {
            startVpnService()
        }
    }

    private fun startVpnService() {
        startService(Intent(this, AdBlockVpnService::class.java).setAction(AdBlockVpnService.ACTION_START))
    }

    private fun updateList() {
        updateButton.isEnabled = false
        updateButton.text = "Mengunduh daftar..."
        thread {
            val ok = BlockList.update(applicationContext)
            runOnUiThread {
                updateButton.isEnabled = true
                updateButton.text = "Perbarui daftar iklan"
                Toast.makeText(
                    this,
                    if (ok) "Daftar diperbarui: ${BlockList.size} domain" else "Gagal mengunduh, cek koneksi",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Matikan filter sementara (VPN ditutup penuh), lalu menyala lagi otomatis. */
    private fun pauseFilter(minutes: Int) {
        if (!AdBlockVpnService.running) {
            Toast.makeText(this, "Filter sedang mati", Toast.LENGTH_SHORT).show()
            return
        }
        startService(
            Intent(this, AdBlockVpnService::class.java)
                .setAction(AdBlockVpnService.ACTION_PAUSE)
                .putExtra(AdBlockVpnService.EXTRA_MINUTES, minutes)
        )
        Toast.makeText(this, "Filter dijeda $minutes menit", Toast.LENGTH_SHORT).show()
    }

    private fun shareCrash() {
        val text = App.readCrash(application)
        if (text == null) {
            Toast.makeText(this, "Belum ada error yang tercatat", Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "Bagikan log error"))
    }

    private fun startRecording() {
        if (!isPopupServiceEnabled()) {
            Toast.makeText(this, "Aktifkan dulu izin Aksesibilitas AdsGuard", Toast.LENGTH_LONG).show()
            return
        }
        AdDump.arm(30_000)
        Toast.makeText(
            this,
            "Merekam 30 detik. Buka aplikasi yang menampilkan iklan, tunggu iklan muncul, lalu kembali ke sini.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun shareDump() {
        val text = AdDump.read(this)
        if (text == null) {
            Toast.makeText(this, "Belum ada rekaman", Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "Bagikan rekaman layar"))
    }

    private fun isPopupServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val me = ComponentName(this, PopupBlockerService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(me, ignoreCase = true) }
    }

    private fun refresh() {
        val vpnOn = AdBlockVpnService.running
        val pausedUntil = AdBlockVpnService.pausedUntil
        val paused = !vpnOn && pausedUntil > System.currentTimeMillis()
        vpnStatus.text = when {
            vpnOn -> "Filter iklan: AKTIF"
            paused -> "Filter iklan: DIJEDA sampai " +
                java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(pausedUntil))
            else -> "Filter iklan: MATI"
        }
        vpnButton.text = when {
            vpnOn -> "Matikan filter iklan"
            paused -> "Lanjutkan sekarang"
            else -> "Aktifkan filter iklan"
        }

        popupStatus.text = if (isPopupServiceEnabled()) {
            "Penutup pop-up: AKTIF"
        } else {
            "Penutup pop-up: MATI (aktifkan di Aksesibilitas)"
        }

        stats.text = "Permintaan iklan diblokir: ${AdBlockVpnService.blockedCount.get()}\n" +
            "Permintaan biasa diteruskan: ${AdBlockVpnService.allowedCount.get()}\n" +
            "Pop-up ditutup: ${PopupBlockerService.closedCount.get()}\n" +
            "Domain dalam daftar: ${BlockList.size}\n" +
            "Diblokir lewat AdGuard DNS: ${Upstream.blockedByAdGuard.get()}\n" +
            "Status AdGuard DNS: ${Upstream.statusText()}"
    }

    // -------------------------------------------------------------------- UI

    private fun buildUi(): ScrollView {
        val pad = dp(20)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(32), pad, pad)
        }

        column.addView(TextView(this).apply {
            text = "AdsGuard"
            textSize = 28f
            setTypeface(typeface, Typeface.BOLD)
        })
        column.addView(TextView(this).apply {
            text = "Blokir iklan dan pop-up tanpa root dan tanpa mengubah pengaturan DNS ponsel."
            textSize = 14f
            setPadding(0, dp(4), 0, dp(20))
        })

        vpnStatus = sectionTitle("Filter iklan: ...")
        column.addView(vpnStatus)
        column.addView(TextView(this).apply {
            text = "Membuat VPN lokal di dalam ponsel untuk menolak permintaan ke domain iklan. " +
                "Tidak ada data yang dikirim ke server lain. Android akan meminta persetujuan VPN satu kali."
            textSize = 13f
            setPadding(0, dp(2), 0, dp(8))
        })
        vpnButton = button("Aktifkan filter iklan") { toggleVpn() }
        column.addView(vpnButton)
        column.addView(button("Jeda 15 menit") { pauseFilter(15) })
        column.addView(button("Jeda 1 jam") { pauseFilter(60) })
        updateButton = button("Perbarui daftar iklan") { updateList() }
        column.addView(updateButton)
        column.addView(Switch(this).apply {
            text = "Filter tambahan dari AdGuard DNS"
            isChecked = Upstream.enabled
            setPadding(0, dp(12), 0, dp(4))
            setOnCheckedChangeListener { _, checked -> Upstream.save(applicationContext, checked) }
        })
        column.addView(TextView(this).apply {
            text = "Memakai daftar blokir AdGuard lewat HTTPS (port 443). Kalau jaringan (mis. Wi-Fi kantor) " +
                "menolaknya, otomatis kembali ke DNS jaringan sehingga koneksi tetap jalan. " +
                "Matikan kalau ada situs kantor yang bermasalah."
            textSize = 12f
            setPadding(0, 0, 0, dp(8))
        })
        column.addView(Switch(this).apply {
            text = "Mulai otomatis saat hp dinyalakan"
            isChecked = Prefs.autoStart(applicationContext)
            setPadding(0, dp(8), 0, dp(4))
            setOnCheckedChangeListener { _, checked -> Prefs.setAutoStart(applicationContext, checked) }
        })
        column.addView(TextView(this).apply {
            text = "Agar berjalan, izin VPN harus pernah disetujui, dan di pengaturan hp AdsGuard perlu " +
                "izin Mulai otomatis (Autostart) serta hemat baterai Tanpa batasan."
            textSize = 12f
            setPadding(0, 0, 0, dp(8))
        })

        popupStatus = sectionTitle("Penutup pop-up: ...")
        popupStatus.setPadding(0, dp(24), 0, 0)
        column.addView(popupStatus)
        column.addView(TextView(this).apply {
            text = "Menutup iklan layar penuh dan pop-up dengan menekan tombol tutupnya. Perlu izin Aksesibilitas. " +
                "Di Android 13 ke atas, kalau pilihannya abu-abu: Info aplikasi > menu titik tiga > Izinkan setelan terbatas. " +
                "Catatan: beberapa aplikasi bank menolak berjalan selama Aksesibilitas aktif, jadi matikan " +
                "layanan ini saat memakainya. Filter iklan di atas tetap bekerja tanpa Aksesibilitas."
            textSize = 13f
            setPadding(0, dp(2), 0, dp(8))
        })
        column.addView(button("Buka pengaturan Aksesibilitas") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        column.addView(button("Buka info aplikasi (setelan terbatas)") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.parse("package:$packageName"))
            )
        })

        column.addView(sectionTitle("Iklan masih lolos?").apply { setPadding(0, dp(28), 0, 0) })
        column.addView(TextView(this).apply {
            text = "Lihat domain yang diminta aplikasi lalu blokir manual. Atau rekam layar iklan supaya aturan " +
                "penutupnya bisa dibuat tepat. Rekaman berisi teks yang tampil di layar saat merekam, jadi " +
                "periksa dulu sebelum dibagikan."
            textSize = 13f
            setPadding(0, dp(2), 0, dp(8))
        })
        column.addView(button("Lihat aktivitas DNS") {
            startActivity(Intent(this, LogActivity::class.java))
        })
        column.addView(button("Aplikasi dikecualikan (absensi, bank, dll)") {
            startActivity(Intent(this, ExcludeActivity::class.java))
        })
        column.addView(button("Rekam layar iklan (30 detik)") { startRecording() })
        column.addView(button("Bagikan hasil rekaman") { shareDump() })
        column.addView(button("Bagikan log error") { shareCrash() })

        stats = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(28), 0, 0)
        }
        column.addView(stats)

        return ScrollView(this).apply {
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setAllCaps(false)
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

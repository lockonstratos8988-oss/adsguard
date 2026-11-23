package com.adshield.app

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Satu permintaan DNS yang tercatat oleh filter. */
class DnsEntry(val domain: String, val blocked: Boolean, val time: Long, val byAdGuard: Boolean = false)

/**
 * Menampilkan domain yang baru-baru ini diminta oleh aplikasi di ponsel.
 * Cara pakai: buka aplikasi yang menampilkan iklan, kembali ke sini, tekan Segarkan,
 * lalu blokir domain yang jelas milik iklan.
 */
class LogActivity : ComponentActivity() {

    private lateinit var header: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(28), pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Aktivitas DNS"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })
        header = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(header)
        root.addView(Button(this).apply {
            text = "Segarkan"
            setAllCaps(false)
            setOnClickListener { render() }
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(
            ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        BlockList.ensureLoaded(applicationContext)
        render()
    }

    private fun render() {
        header.text = if (AdBlockVpnService.running) {
            "Buka aplikasi yang menampilkan iklan, kembali ke sini, tekan Segarkan, lalu tekan Blokir pada " +
                "domain yang jelas milik iklan (mengandung ads, ad, track, banner, atau nama jaringan iklan). " +
                "Setelah itu tutup paksa aplikasinya lalu buka lagi."
        } else {
            "Filter iklan sedang MATI sehingga belum ada yang tercatat. Aktifkan dulu di layar utama."
        }

        list.removeAllViews()
        val entries = AdBlockVpnService.recentQueries()
        if (entries.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "Belum ada permintaan DNS yang tercatat."
                setPadding(0, dp(16), 0, 0)
            })
            return
        }

        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        for (e in entries.take(150)) {
            val blockedNow = !BlockList.isAllowed(e.domain) && (e.byAdGuard || BlockList.isBlocked(e.domain))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val label = TextView(this).apply {
                text = (if (blockedNow) "⛔ " else "") + e.domain + "\n" + fmt.format(Date(e.time)) +
                    (if (blockedNow && e.byAdGuard) " · diblokir AdGuard" else "")
                textSize = 13f
            }
            row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            if (!blockedNow) {
                row.addView(smallButton("Blokir") {
                    BlockList.blockDomain(applicationContext, e.domain)
                    render()
                })
            } else {
                row.addView(smallButton("Izinkan") {
                    BlockList.allowDomain(applicationContext, e.domain)
                    render()
                })
            }
            list.addView(row)
        }
    }

    private fun smallButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setAllCaps(false)
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

package com.adshield.app

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.widget.doOnTextChanged
import kotlin.concurrent.thread

/**
 * Pilih aplikasi yang tidak boleh lewat filter AdsGuard, misalnya aplikasi absensi, kantor, atau bank
 * yang gagal login atau menolak jalan saat VPN aktif.
 */
class ExcludeActivity : ComponentActivity() {

    private lateinit var list: LinearLayout
    private var apps: List<Pair<String, String>> = emptyList() // (nama paket, nama aplikasi)
    private val excluded = HashSet<String>()
    private var query = ""
    private var changed = false

    // Kata yang menandakan bank atau dompet digital, dicocokkan dengan kata utuh di nama aplikasi
    // dan potongan nama paket (dipisah titik).
    private val bankWords = setOf(
        "bni", "bri", "bca", "bsi", "btn", "bjb", "bmri", "btpn", "mandiri", "livin", "wondr", "brimo",
        "cimb", "cimbniaga", "octo", "ocbc", "permata", "danamon", "maybank", "panin", "muamalat",
        "jago", "jenius", "seabank", "linkaja", "shopeepay", "gopay", "dana", "ovo"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(28), pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Aplikasi dikecualikan"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Aplikasi yang dicentang tidak lewat AdsGuard sama sekali: DNS-nya langsung dari jaringan, " +
                "dan iklan di dalamnya tidak diblokir. Cocok untuk aplikasi kantor, absensi, atau bank yang " +
                "gagal login atau menolak jalan saat VPN aktif. Perubahan berlaku otomatis."
            textSize = 13f
            setPadding(0, dp(4), 0, dp(8))
        })
        root.addView(Button(this).apply {
            text = "Pilih otomatis bank dan dompet digital"
            setAllCaps(false)
            setOnClickListener { autoSelectBanks() }
        })
        root.addView(EditText(this).apply {
            hint = "Cari aplikasi"
            setSingleLine()
            doOnTextChanged { text, _, _, _ ->
                query = text?.toString().orEmpty().trim().lowercase()
                render()
            }
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(
            ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)
        load()
    }

    override fun onPause() {
        super.onPause()
        if (changed && AdBlockVpnService.running) {
            startService(
                Intent(this, AdBlockVpnService::class.java).setAction(AdBlockVpnService.ACTION_RESTART)
            )
        }
        changed = false
    }

    private fun load() {
        val pm = packageManager
        thread {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val found = pm.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.applicationInfo }
                .filter { it.packageName != packageName }
                .distinctBy { it.packageName }
                .map { Pair(it.packageName, pm.getApplicationLabel(it).toString()) }
            runOnUiThread {
                apps = found
                excluded.clear()
                excluded.addAll(Excluded.get(applicationContext))
                render()
            }
        }
    }

    private fun render() {
        list.removeAllViews()
        val shown = apps
            .filter {
                query.isEmpty() || it.second.lowercase().contains(query) || it.first.lowercase().contains(query)
            }
            .sortedWith(compareBy<Pair<String, String>>({ it.first !in excluded }, { it.second.lowercase() }))
        if (shown.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "Tidak ada aplikasi yang cocok."
                setPadding(0, dp(16), 0, 0)
            })
            return
        }
        for ((pkg, label) in shown) {
            list.addView(CheckBox(this).apply {
                text = "$label\n$pkg"
                textSize = 14f
                isChecked = pkg in excluded
                setPadding(0, dp(8), 0, dp(8))
                setOnCheckedChangeListener { _, checked ->
                    if (checked) excluded.add(pkg) else excluded.remove(pkg)
                    Excluded.set(applicationContext, pkg, checked)
                    changed = true
                }
            })
        }
    }

    private fun autoSelectBanks() {
        var added = 0
        for ((pkg, label) in apps) {
            if (pkg !in excluded && looksLikeBank(pkg, label)) {
                excluded.add(pkg)
                Excluded.set(applicationContext, pkg, true)
                added++
            }
        }
        if (added > 0) changed = true
        Toast.makeText(
            this,
            if (added > 0) {
                "$added aplikasi dicentang. Periksa daftar teratas dan hilangkan centang yang bukan bank."
            } else {
                "Tidak ada aplikasi bank baru yang dikenali"
            },
            Toast.LENGTH_LONG
        ).show()
        render()
    }

    private fun looksLikeBank(pkg: String, label: String): Boolean {
        val words = label.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        if (words.any { it in bankWords || it.contains("bank") }) return true
        val segments = pkg.lowercase().split('.')
        return segments.any { it in bankWords || it.contains("bank") }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

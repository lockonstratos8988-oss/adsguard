package com.adshield.app

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Klien AdGuard DNS lewat DNS-over-HTTPS (HTTPS biasa, port 443).
 *
 * Kenapa tidak "DNS Pribadi" bawaan Android: DNS Pribadi memakai port 853 yang sering diblokir jaringan kantor,
 * dan kalau gagal Android memutus internetnya. Di sini AdGuard hanya filter tambahan. Kalau AdGuard tidak
 * terjangkau, pertanyaan DNS otomatis dialihkan ke DNS jaringan, jadi koneksi kantor tetap jalan.
 *
 * Pemutus otomatis: 3 kegagalan beruntun menjeda AdGuard selama 5 menit supaya browsing tidak melambat.
 */
object Upstream {
    private const val DOH_URL = "https://dns.adguard-dns.com/dns-query"
    private const val CONNECT_TIMEOUT_MS = 1500
    private const val READ_TIMEOUT_MS = 2000
    private const val FAIL_LIMIT = 3
    private const val PAUSE_MS = 5 * 60 * 1000L
    private const val PREFS = "adsguard_prefs"
    private const val KEY_ENABLED = "adguard_upstream"

    @Volatile
    var enabled = true

    @Volatile
    var lastOkAt = 0L

    @Volatile
    var pausedUntil = 0L

    val blockedByAdGuard = AtomicLong(0)
    private val failures = AtomicInteger(0)

    fun load(context: Context) {
        enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)
    }

    fun save(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
        enabled = value
        if (value) {
            pausedUntil = 0L
            failures.set(0)
        }
    }

    fun available(): Boolean = enabled && System.currentTimeMillis() >= pausedUntil

    fun statusText(): String {
        val now = System.currentTimeMillis()
        return when {
            !enabled -> "mati"
            now < pausedUntil -> "tidak terjangkau di jaringan ini, memakai DNS jaringan"
            lastOkAt > 0L -> "terhubung"
            else -> "belum dicoba"
        }
    }

    /** Kirim pertanyaan DNS ke AdGuard DNS. Mengembalikan jawaban mentah, atau null kalau gagal. */
    fun ask(query: ByteArray): ByteArray? {
        if (!available() || query.size < 12) return null
        var conn: HttpURLConnection? = null
        try {
            conn = URL(DOH_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/dns-message")
            conn.setRequestProperty("Accept", "application/dns-message")
            conn.setFixedLengthStreamingMode(query.size)
            conn.outputStream.use { it.write(query) }
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val body = conn.inputStream.use { it.readBytes() }
            if (body.size < 12) throw IOException("jawaban terlalu pendek")
            // Samakan ID dengan pertanyaan asli supaya aplikasi mengenali jawabannya.
            body[0] = query[0]
            body[1] = query[1]
            failures.set(0)
            lastOkAt = System.currentTimeMillis()
            return body
        } catch (e: Exception) {
            try {
                conn?.disconnect()
            } catch (ignored: Exception) {
            }
            if (failures.incrementAndGet() >= FAIL_LIMIT) {
                failures.set(0)
                pausedUntil = System.currentTimeMillis() + PAUSE_MS
            }
            return null
        }
    }
}

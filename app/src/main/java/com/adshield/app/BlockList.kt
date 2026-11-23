package com.adshield.app

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Daftar domain iklan. Sumbernya:
 *  - assets/blocklist.txt (daftar awal),
 *  - filesDir/hosts.txt (hasil "Perbarui daftar iklan"),
 *  - filesDir/custom_block.txt (domain yang kamu blokir sendiri dari layar Aktivitas DNS),
 *  - filesDir/custom_allow.txt (domain yang kamu izinkan; mengalahkan semua daftar blokir dan filter AdGuard).
 */
object BlockList {

    private const val UPDATE_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    private const val DOWNLOADED_FILE = "hosts.txt"
    private const val CUSTOM_FILE = "custom_block.txt"
    private const val ALLOW_FILE = "custom_allow.txt"

    @Volatile
    private var domains: HashSet<String> = HashSet()

    @Volatile
    private var custom: HashSet<String> = HashSet()

    @Volatile
    private var allow: HashSet<String> = HashSet()

    @Volatile
    private var loaded = false

    val size: Int get() = domains.size + custom.size

    fun ensureLoaded(context: Context) {
        if (!loaded) load(context)
    }

    fun load(context: Context) {
        val set = HashSet<String>()
        context.assets.open("blocklist.txt").bufferedReader().useLines { lines ->
            lines.forEach { parseLine(it)?.let(set::add) }
        }
        val downloaded = File(context.filesDir, DOWNLOADED_FILE)
        if (downloaded.exists()) {
            downloaded.bufferedReader().useLines { lines ->
                lines.forEach { parseLine(it)?.let(set::add) }
            }
        }
        domains = set
        custom = readSet(File(context.filesDir, CUSTOM_FILE))
        allow = readSet(File(context.filesDir, ALLOW_FILE))
        loaded = true
    }

    /** True kalau domain itu, atau domain induknya, diblokir oleh daftar (kecuali sudah diizinkan). */
    fun isBlocked(host: String): Boolean =
        !matches(allow, host) && (matches(domains, host) || matches(custom, host))

    /** True kalau kamu sudah mengizinkan domain ini (atau domain induknya). */
    fun isAllowed(host: String): Boolean = matches(allow, host)

    /** Blokir domain (dan subdomainnya) dan cabut izin sebelumnya. */
    @Synchronized
    fun blockDomain(context: Context, domain: String) {
        ensureLoaded(context)
        val d = normalize(domain)
        if (d.isEmpty() || !d.contains('.')) return
        val nextAllow = HashSet(allow)
        removeChain(nextAllow, d)
        allow = nextAllow
        saveSet(File(context.filesDir, ALLOW_FILE), nextAllow)
        val nextCustom = HashSet(custom)
        nextCustom.add(d)
        custom = nextCustom
        saveSet(File(context.filesDir, CUSTOM_FILE), nextCustom)
    }

    /** Izinkan domain (dan subdomainnya) walau ada di daftar atau diblokir AdGuard. */
    @Synchronized
    fun allowDomain(context: Context, domain: String) {
        ensureLoaded(context)
        val d = normalize(domain)
        if (d.isEmpty() || !d.contains('.')) return
        val nextCustom = HashSet(custom)
        removeChain(nextCustom, d)
        custom = nextCustom
        saveSet(File(context.filesDir, CUSTOM_FILE), nextCustom)
        val nextAllow = HashSet(allow)
        nextAllow.add(d)
        allow = nextAllow
        saveSet(File(context.filesDir, ALLOW_FILE), nextAllow)
    }

    /**
     * Unduh daftar terbaru kalau belum pernah diunduh atau sudah lebih dari 7 hari.
     * Percobaan dibatasi sekali per 6 jam supaya tidak terus mencoba saat jaringan bermasalah.
     * Jalankan di thread latar belakang.
     */
    fun autoUpdateIfNeeded(context: Context) {
        val file = File(context.filesDir, DOWNLOADED_FILE)
        val now = System.currentTimeMillis()
        val stale = !file.exists() || now - file.lastModified() > 7L * 24 * 3600 * 1000
        if (!stale) return
        val prefs = context.getSharedPreferences("adsguard_prefs", Context.MODE_PRIVATE)
        if (now - prefs.getLong("list_attempt", 0L) < 6L * 3600 * 1000) return
        prefs.edit().putLong("list_attempt", now).apply()
        update(context)
    }

    /** Unduh daftar terbaru. Jalankan di thread latar belakang. Mengembalikan true kalau berhasil. */
    fun update(context: Context): Boolean {
        val tmp = File(context.filesDir, "$DOWNLOADED_FILE.tmp")
        return try {
            val conn = URL(UPDATE_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            conn.disconnect()
            val target = File(context.filesDir, DOWNLOADED_FILE)
            if (target.exists()) target.delete()
            val ok = tmp.renameTo(target)
            if (ok) load(context)
            ok
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    private fun matches(set: Set<String>, host: String): Boolean {
        var h = normalize(host)
        while (h.contains('.')) {
            if (set.contains(h)) return true
            h = h.substringAfter('.')
        }
        return false
    }

    private fun normalize(domain: String): String = domain.lowercase().trim().trimEnd('.')

    private fun removeChain(set: HashSet<String>, domain: String) {
        var h = domain
        while (h.isNotEmpty()) {
            set.remove(h)
            if (!h.contains('.')) break
            h = h.substringAfter('.')
        }
    }

    private fun readSet(file: File): HashSet<String> {
        val result = HashSet<String>()
        if (file.exists()) {
            file.bufferedReader().useLines { lines ->
                lines.forEach { parseLine(it)?.let(result::add) }
            }
        }
        return result
    }

    private fun saveSet(file: File, set: Set<String>) {
        file.writeText(set.sorted().joinToString("\n"))
    }

    private fun parseLine(raw: String): String? {
        val line = raw.substringBefore('#').trim()
        if (line.isEmpty()) return null
        val parts = line.split(Regex("\\s+"))
        val host = when {
            parts.size == 1 -> parts[0]
            parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1" -> parts[1]
            else -> return null
        }.lowercase()
        if (host == "localhost" || host == "local" || host.startsWith("localhost.") ||
            host == "broadcasthost" || !host.contains('.')
        ) return null
        return host
    }
}

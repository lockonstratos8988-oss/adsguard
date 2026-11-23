package com.adshield.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Filter iklan lokal. Aplikasi membuat "VPN" yang hanya menangkap pertanyaan DNS
 * (alamat DNS palsu 10.111.222.1). Pertanyaan untuk domain iklan dijawab "tidak ada",
 * sisanya diteruskan ke DNS asli jaringanmu. Lalu lintas lain TIDAK lewat VPN ini
 * dan tidak ada data yang keluar ke server pihak ketiga.
 */
class AdBlockVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.adshield.app.START"
        const val ACTION_STOP = "com.adshield.app.STOP"
        const val ACTION_RESTART = "com.adshield.app.RESTART"
        const val ACTION_PAUSE = "com.adshield.app.PAUSE"
        const val EXTRA_MINUTES = "minutes"

        private const val VPN_ADDRESS = "10.111.222.2"
        private const val DNS_ADDRESS = "10.111.222.1"
        private const val CHANNEL_ID = "adshield_status"
        private const val NOTIFICATION_ID = 1

        @Volatile
        var running = false

        /** Sampai kapan (ms) filter dijeda; 0 kalau tidak sedang dijeda. */
        @Volatile
        var pausedUntil = 0L

        val blockedCount = AtomicLong(0)
        val allowedCount = AtomicLong(0)

        // Catatan permintaan DNS terbaru (untuk layar "Aktivitas DNS")
        private val logLock = Any()
        private val dnsLog = LinkedHashMap<String, DnsEntry>()

        fun recordQuery(domain: String, blocked: Boolean, byAdGuard: Boolean = false) {
            synchronized(logLock) {
                dnsLog.remove(domain)
                dnsLog[domain] = DnsEntry(domain, blocked, System.currentTimeMillis(), byAdGuard)
                while (dnsLog.size > 300) {
                    dnsLog.remove(dnsLog.keys.first())
                }
            }
        }

        fun recentQueries(): List<DnsEntry> = synchronized(logLock) {
            dnsLog.values.toList().asReversed()
        }

        private val FALLBACK_DNS: InetAddress =
            InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))
    }

    private var tun: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private var pool: ExecutorService? = null

    private var cachedDns: InetAddress? = null
    private var cachedAt = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val resumeRunnable = Runnable { resumeFromPause() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Dipanggil lewat startForegroundService, jadi startForeground wajib dipanggil dulu.
                showForegroundNotification()
                cancelPause()
                stopVpn()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                pauseFilter((intent?.getIntExtra(EXTRA_MINUTES, 15) ?: 15).coerceIn(1, 240))
                return START_STICKY
            }
            ACTION_RESTART -> {
                cancelPause()
                stopVpn()
            }
            // START (juga untuk melanjutkan dari jeda) atau restart otomatis oleh sistem
            else -> cancelPause()
        }
        showForegroundNotification()
        startVpn()
        return START_STICKY
    }

    /** Matikan filter (VPN ditutup sepenuhnya) selama [minutes] menit, lalu nyalakan lagi otomatis. */
    private fun pauseFilter(minutes: Int) {
        handler.removeCallbacks(resumeRunnable)
        pausedUntil = System.currentTimeMillis() + minutes * 60_000L
        // Layanan tetap berstatus foreground selama jeda supaya timer lanjut tidak ikut dimatikan sistem.
        showForegroundNotification()
        stopVpn(removeNotification = false)
        handler.postDelayed(resumeRunnable, minutes * 60_000L)
    }

    private fun resumeFromPause() {
        pausedUntil = 0L
        showForegroundNotification()
        startVpn()
    }

    private fun cancelPause() {
        handler.removeCallbacks(resumeRunnable)
        pausedUntil = 0L
    }

    private fun startVpn() {
        if (running) return

        Upstream.load(applicationContext)
        val builder = Builder()
            .setSession("AdsGuard")
            .addAddress(VPN_ADDRESS, 32)
            .addDnsServer(DNS_ADDRESS)
            .addRoute(DNS_ADDRESS, 32) // hanya DNS yang lewat sini
            .setMtu(1500)
            .setBlocking(true)
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: Exception) {
            // abaikan, soket DNS tetap dilindungi lewat protect()
        }
        // Aplikasi yang kamu kecualikan (mis. absensi kantor) tidak lewat VPN ini sama sekali.
        for (pkg in Excluded.get(applicationContext)) {
            try {
                builder.addDisallowedApplication(pkg)
            } catch (e: Exception) {
                // aplikasi sudah dicopot, lewati
            }
        }

        val fd = builder.establish()
        if (fd == null) {
            stopSelf()
            return
        }
        tun = fd
        running = true
        notifyTile()
        pool = Executors.newFixedThreadPool(6)
        reader = Thread({ runLoop(fd) }, "adshield-reader").also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun stopVpn(removeNotification: Boolean = true) {
        running = false
        try {
            tun?.close()
        } catch (e: Exception) {
        }
        tun = null
        pool?.shutdownNow()
        pool = null
        reader?.interrupt()
        reader = null
        if (removeNotification) stopForegroundCompat()
        notifyTile()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        cancelPause()
        stopVpn()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- paket

    private fun runLoop(fd: ParcelFileDescriptor) {
        try {
            BlockList.load(applicationContext)
        } catch (e: Exception) {
            // tetap jalan dengan daftar kosong daripada berhenti total
        }
        // Perbarui daftar iklan di latar belakang kalau belum pernah diunduh atau sudah lama.
        Thread {
            try {
                BlockList.autoUpdateIfNeeded(applicationContext)
            } catch (e: Exception) {
                // abaikan, filter tetap jalan dengan daftar yang ada
            }
        }.apply { isDaemon = true }.start()
        val input = FileInputStream(fd.fileDescriptor)
        val output = FileOutputStream(fd.fileDescriptor)
        val buf = ByteArray(32767)
        try {
            while (running && tun === fd) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) {
                    Thread.sleep(20)
                    continue
                }
                handlePacket(buf, n, output)
            }
        } catch (e: Exception) {
            // tun ditutup saat berhenti
        }
    }

    private fun handlePacket(p: ByteArray, len: Int, out: FileOutputStream) {
        if (len < 28) return
        if ((p[0].toInt() shr 4) != 4) return                 // hanya IPv4
        val ihl = (p[0].toInt() and 0x0F) * 4
        if (ihl < 20 || len < ihl + 8) return
        if ((p[9].toInt() and 0xFF) != 17) return             // hanya UDP
        if (u16(p, ihl + 2) != 53) return                     // hanya port DNS

        val dnsOff = ihl + 8
        val dnsLen = minOf(u16(p, ihl + 4) - 8, len - dnsOff)
        if (dnsLen < 12) return

        val question = DnsPacket.parseQuestion(p, dnsOff, dnsLen)
        if (question != null && BlockList.isBlocked(question.name)) {
            blockedCount.incrementAndGet()
            recordQuery(question.name.lowercase(), true)
            val answer = DnsPacket.buildNxDomain(p, dnsOff, question)
            writeUdpResponse(out, p, ihl, answer)
            return
        }

        allowedCount.incrementAndGet()
        if (question != null) recordQuery(question.name.lowercase(), false)
        val query = p.copyOfRange(dnsOff, dnsOff + dnsLen)
        val header = p.copyOf(ihl + 8)
        val domain = question?.name?.lowercase()
        pool?.execute {
            val outcome = resolve(query, domain) ?: return@execute
            if (outcome.blockedByAdGuard && domain != null) {
                allowedCount.decrementAndGet()
                blockedCount.incrementAndGet()
                Upstream.blockedByAdGuard.incrementAndGet()
                recordQuery(domain, true, true)
            }
            writeUdpResponse(out, header, ihl, outcome.answer)
        }
    }

    private class Outcome(val answer: ByteArray, val blockedByAdGuard: Boolean)

    private val internalSuffixes = listOf(
        ".local", ".lan", ".internal", ".intranet", ".corp", ".home", ".localdomain",
        ".home.arpa", ".in-addr.arpa", ".ip6.arpa"
    )

    /**
     * 1) Tanya AdGuard DNS lewat HTTPS (port 443, jarang diblokir kantor). Jawaban "terblokir" dari AdGuard
     *    (REFUSED atau alamat 0.0.0.0) diubah jadi NXDOMAIN untuk aplikasi.
     * 2) Kalau AdGuard tidak terjangkau, atau tidak mengenal nama itu (mis. nama internal kantor),
     *    tanya DNS jaringan seperti biasa. Jadi koneksi kantor tetap jalan.
     */
    private fun resolve(query: ByteArray, domain: String?): Outcome? {
        if (domain != null && Upstream.available() &&
            !BlockList.isAllowed(domain) && !isInternalName(domain)
        ) {
            val ag = Upstream.ask(query)
            if (ag != null) {
                if (DnsPacket.rcode(ag) == 5 || DnsPacket.isNullAnswer(ag)) {
                    val q = DnsPacket.parseQuestion(query, 0, query.size)
                    if (q != null) return Outcome(DnsPacket.buildNxDomain(query, 0, q), true)
                }
                if (DnsPacket.rcode(ag) == 0) return Outcome(ag, false)
            }
        }
        val answer = resolveUpstream(query) ?: return null
        return Outcome(answer, false)
    }

    private fun isInternalName(d: String): Boolean {
        if (!d.contains('.')) return true
        return internalSuffixes.any { d.endsWith(it) }
    }

    private fun resolveUpstream(query: ByteArray): ByteArray? {
        val servers = listOf(underlyingDns(), FALLBACK_DNS).distinct()
        for (server in servers) {
            try {
                DatagramSocket().use { socket ->
                    protect(socket) // supaya tidak masuk lagi ke VPN ini
                    socket.soTimeout = 2500
                    socket.send(DatagramPacket(query, query.size, server, 53))
                    val rb = ByteArray(4096)
                    val rp = DatagramPacket(rb, rb.size)
                    socket.receive(rp)
                    return rb.copyOf(rp.length)
                }
            } catch (e: Exception) {
                // coba server berikutnya
            }
        }
        return null
    }

    /** DNS asli dari jaringan aktif (Wi-Fi/seluler), bukan milik VPN ini. */
    @Suppress("DEPRECATION")
    private fun underlyingDns(): InetAddress {
        val now = System.currentTimeMillis()
        cachedDns?.let { if (now - cachedAt < 30_000) return it }

        var found: InetAddress? = null
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                val dns = cm.getLinkProperties(net)?.dnsServers
                    ?.firstOrNull { it is Inet4Address && it.hostAddress != DNS_ADDRESS }
                if (dns != null) {
                    found = dns
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) break
                }
            }
        } catch (e: Exception) {
            // pakai cadangan
        }
        val result = found ?: FALLBACK_DNS
        cachedDns = result
        cachedAt = now
        return result
    }

    /** Bungkus jawaban DNS menjadi paket IPv4+UDP lalu tulis balik ke tun. */
    private fun writeUdpResponse(out: FileOutputStream, req: ByteArray, ihl: Int, dns: ByteArray) {
        val total = 28 + dns.size
        val r = ByteArray(total)
        r[0] = 0x45.toByte()
        put16(r, 2, total)
        put16(r, 6, 0x4000)                    // DF
        r[8] = 64
        r[9] = 17
        System.arraycopy(req, 16, r, 12, 4)    // asal = tujuan semula (DNS palsu)
        System.arraycopy(req, 12, r, 16, 4)    // tujuan = pengirim semula
        put16(r, 10, ipChecksum(r, 20))
        put16(r, 20, 53)
        r[22] = req[ihl]                       // port tujuan = port asal permintaan
        r[23] = req[ihl + 1]
        put16(r, 24, 8 + dns.size)
        put16(r, 26, 0)                        // checksum UDP 0 = tidak dipakai (IPv4)
        System.arraycopy(dns, 0, r, 28, dns.size)
        try {
            synchronized(out) { out.write(r) }
        } catch (e: Exception) {
            // tun sudah ditutup
        }
    }

    // --------------------------------------------------------- notifikasi

    private fun showForegroundNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Status AdsGuard", NotificationManager.IMPORTANCE_LOW)
            )
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val paused = pausedUntil > System.currentTimeMillis()
            val builder = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentIntent(open)
                .setOngoing(true)
            if (paused) {
                val until = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(pausedUntil))
                builder.setContentTitle("AdsGuard dijeda")
                    .setContentText("Filter mati sampai $until, lalu menyala lagi otomatis")
                builder.addAction(
                    notificationAction(
                        "Lanjutkan", android.R.drawable.ic_media_play, 1,
                        Intent(this, AdBlockVpnService::class.java).setAction(ACTION_START)
                    )
                )
            } else {
                builder.setContentTitle("AdsGuard aktif")
                    .setContentText("Domain iklan sedang diblokir")
                builder.addAction(
                    notificationAction(
                        "Jeda 15 menit", android.R.drawable.ic_media_pause, 2,
                        Intent(this, AdBlockVpnService::class.java)
                            .setAction(ACTION_PAUSE)
                            .putExtra(EXTRA_MINUTES, 15)
                    )
                )
            }
            val notification = builder.build()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // filter tetap berjalan walau notifikasi gagal ditampilkan
        }
    }

    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
        }
    }

    private fun notificationAction(
        label: String,
        iconRes: Int,
        requestCode: Int,
        intent: Intent
    ): Notification.Action {
        val pi = PendingIntent.getService(
            this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(Icon.createWithResource(this, iconRes), label, pi).build()
    }

    /** Minta ubin Pengaturan Cepat memperbarui tampilannya. */
    private fun notifyTile() {
        try {
            android.service.quicksettings.TileService.requestListeningState(
                this, android.content.ComponentName(this, FilterTileService::class.java)
            )
        } catch (e: Exception) {
            // ubin belum ditambahkan atau tidak didukung
        }
    }

    // ------------------------------------------------------------ utilitas

    private fun u16(b: ByteArray, i: Int): Int =
        ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    private fun put16(b: ByteArray, i: Int, v: Int) {
        b[i] = (v shr 8).toByte()
        b[i + 1] = v.toByte()
    }

    private fun ipChecksum(b: ByteArray, len: Int): Int {
        var sum = 0L
        var i = 0
        while (i < len) {
            sum += ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
            i += 2
        }
        while ((sum shr 16) != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv().toInt() and 0xFFFF
    }
}

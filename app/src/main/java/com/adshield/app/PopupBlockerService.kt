package com.adshield.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Menutup iklan layar penuh dan pop-up secara otomatis.
 *
 * Sebuah layar dianggap "layar iklan" kalau:
 *  - nama Activity/jendelanya cocok dengan pola iklan (mis. com.google.android.gms.ads.AdActivity), ATAU
 *  - ada lencana "Ad/Iklan/Advertisement" di bagian atas DAN tombol ajakan (Open/Install/Buka/...) di bagian
 *    bawah layar, yaitu bentuk iklan layar penuh seperti yang muncul saat aplikasi dibuka.
 *
 * Di layar iklan, urutan tindakannya:
 *  1. Klik tombol tutup/lewati: berdasarkan label ("Close", "Skip ad", "Skip 3s", "Tutup iklan", "X", ...),
 *     berdasarkan id elemen (mengandung close/skip/dismiss), atau ikon kecil tanpa label di pojok atas.
 *  2. Kalau tombol belum ada (iklan masih menghitung mundur), layar dicek ulang tiap 1 detik.
 *  3. Kalau tetap tidak ada tombol tutup setelah beberapa detik, tekan Kembali satu kali.
 *
 * Di luar layar iklan, hanya tombol tutup yang jelas milik iklan ("Close ad", "Tutup iklan", ...) yang diklik.
 * Isi layar hanya dibaca di memori, tidak disimpan kecuali kamu menekan "Rekam layar iklan".
 */
class PopupBlockerService : AccessibilityService() {

    companion object {
        val closedCount = AtomicLong(0)

        // Aplikasi yang tidak pernah disentuh (sistem, peluncur, dialer, pemasang aplikasi, dll).
        private val EXCLUDED_PREFIXES = listOf(
            "com.android.systemui",
            "com.android.settings",
            "com.android.launcher",
            "com.android.dialer",
            "com.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.packageinstaller",
            "com.google.android.permissioncontroller",
            "com.google.android.dialer",
            "com.google.android.apps.nexuslauncher",
            "com.google.android.inputmethod",
            "com.sec.android.app.launcher",
            "com.miui.home",
            "com.coloros.launcher",
            "com.oppo.launcher",
            "com.vivo.launcher",
            "com.adshield.app"
        )

        // Tombol tutup yang jelas milik iklan.
        private val STRONG_CLOSE = setOf(
            "close ad", "close advertisement", "dismiss ad", "skip ad", "skip ads", "skip advertisement",
            "tutup iklan", "lewati iklan"
        )

        // Tombol tutup umum, hanya dipakai di layar yang sudah dipastikan layar iklan.
        private val GENERIC_CLOSE = setOf(
            "close", "dismiss", "skip", "tutup", "lewati", "x", "✕", "✖", "×", "✗"
        )

        // "Skip 3", "Skip ad 5s", "Close in 3", "Tutup 4", "Lewati iklan 3 detik"
        private val SKIP_COUNTDOWN = Regex(
            "^(skip|lewati|tutup|close)(\\s+(ad|ads|iklan))?(\\s+in)?\\s*\\d+\\s*(s|dtk|detik|sec|seconds)?$"
        )

        private val CLOSE_ID_HINTS = listOf(
            "close", "skip", "dismiss", "cross", "btn_x", "iv_x", "img_x"
        )

        private val AD_MARKERS = setOf(
            "ad", "ads", "iklan", "advertisement", "advertisements", "ad •", "iklan •"
        )

        private val CTA_LABELS = setOf(
            "open", "install", "instal", "pasang", "buka", "download", "unduh", "learn more",
            "pelajari lebih lanjut", "play now", "main sekarang", "visit site", "kunjungi situs",
            "get", "dapatkan", "shop now", "sign up", "daftar sekarang", "apply now"
        )

        private val AD_CLASS_HINTS = listOf(
            "adactivity", "interstitial", "fullscreenad", "rewardedad", ".ads.", "applovin",
            "mintegral", "unityads", "vungle", "chartboost", "inmobi", "startapp", "ironsource",
            "adcolony", "mopub", "pangle", "bytedance.sdk.openadsdk"
        )

        private const val SCAN_THROTTLE_MS = 500L
        private const val ACTION_COOLDOWN_MS = 800L
        private const val RECHECK_MS = 1000L
        private const val RECHECK_MAX = 15
        private const val BACK_GRACE_FULLSCREEN_MS = 4000L
        private const val BACK_GRACE_CLASS_MS = 1200L
        private const val BACK_COOLDOWN_MS = 6000L
        private const val DUMP_INTERVAL_MS = 1500L
        private const val MAX_NODES = 700
    }

    private class Found {
        var marker: Rect? = null
        var cta: Rect? = null
        var strongClose: AccessibilityNodeInfo? = null
        var genericClose: AccessibilityNodeInfo? = null
        var cornerRight: AccessibilityNodeInfo? = null
        var cornerLeft: AccessibilityNodeInfo? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var windowPkg = ""
    private var windowClass = ""
    private var lastScanAt = 0L
    private var lastActionAt = 0L
    private var lastBackAt = 0L
    private var lastDumpAt = 0L
    private var adSeenAt = 0L
    private var recheckLeft = 0
    private var recheckPending = false

    private val recheck = Runnable {
        recheckPending = false
        if (recheckLeft > 0) {
            recheckLeft--
            lastScanAt = System.currentTimeMillis()
            try {
                scan()
            } catch (e: Throwable) {
                // abaikan, lihat catatan di onAccessibilityEvent
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            handleEvent(event)
        } catch (e: Throwable) {
            // Kesalahan kecil tidak boleh sampai membuat sistem menganggap layanan ini rusak.
        }
    }

    private fun handleEvent(event: AccessibilityEvent?) {
        event ?: return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return

        val pkg = event.packageName?.toString() ?: return
        if (EXCLUDED_PREFIXES.any { pkg.startsWith(it) }) return

        if (pkg != windowPkg) {
            resetAdState()
            windowPkg = pkg
            windowClass = ""
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            windowClass = event.className?.toString()?.lowercase() ?: ""
        }

        val now = System.currentTimeMillis()
        if (now - lastScanAt < SCAN_THROTTLE_MS) {
            // Pastikan keadaan terbaru tetap diperiksa walau event ini dilewati.
            if (recheckLeft < 2) recheckLeft = 2
            scheduleRecheck()
            return
        }
        lastScanAt = now
        scan()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ inti

    private fun scan() {
        val pkg = windowPkg
        if (pkg.isEmpty()) return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return

        val now = System.currentTimeMillis()
        val dm = resources.displayMetrics
        val found = inspect(root, dm.widthPixels, dm.heightPixels, dm.density)

        val m = found.marker
        val c = found.cta
        val classHint = AD_CLASS_HINTS.any { windowClass.contains(it) }
        val fullScreenAd = m != null && c != null &&
            m.top < dm.heightPixels * 0.25 && c.top > dm.heightPixels * 0.55
        val adScreen = classHint || fullScreenAd

        // Rekaman manual untuk diagnosis (hanya setelah tombol "Rekam layar iklan" ditekan).
        if (now < AdDump.manualUntil && now - lastDumpAt > DUMP_INTERVAL_MS &&
            (m != null || adScreen || !AdDump.savedThisSession)
        ) {
            lastDumpAt = now
            AdDump.savedThisSession = true
            AdDump.save(applicationContext, AdDump.dump(root, dumpHeader(pkg)))
        }

        if (!adScreen) {
            resetAdState()
            // Iklan kecil/banner: hanya tombol tutup yang jelas milik iklan.
            val strong = found.strongClose
            if (m != null && strong != null && now - lastActionAt > ACTION_COOLDOWN_MS && click(strong)) {
                lastActionAt = now
                closedCount.incrementAndGet()
            }
            return
        }

        if (adSeenAt == 0L) {
            adSeenAt = now
            recheckLeft = RECHECK_MAX
        }

        val target = found.strongClose ?: found.genericClose ?: found.cornerRight ?: found.cornerLeft
        if (target != null && now - lastActionAt > ACTION_COOLDOWN_MS && click(target)) {
            lastActionAt = now
            closedCount.incrementAndGet()
            resetAdState()
            return
        }

        val grace = if (classHint) BACK_GRACE_CLASS_MS else BACK_GRACE_FULLSCREEN_MS
        if (now - adSeenAt >= grace && now - lastBackAt > BACK_COOLDOWN_MS) {
            lastBackAt = now
            lastActionAt = now
            if (performGlobalAction(GLOBAL_ACTION_BACK)) closedCount.incrementAndGet()
            resetAdState()
            return
        }

        scheduleRecheck()
    }

    private fun inspect(root: AccessibilityNodeInfo, w: Int, h: Int, density: Float): Found {
        val f = Found()
        val rect = Rect()
        val minSize = (16 * density).toInt()
        val maxSize = (64 * density).toInt()

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var budget = MAX_NODES
        while (stack.isNotEmpty() && budget-- > 0) {
            val node = stack.removeLast()
            if (!node.isVisibleToUser) continue

            val text = node.text?.toString()?.trim().orEmpty()
            val label = (
                if (text.isNotEmpty()) text else node.contentDescription?.toString()?.trim().orEmpty()
                ).lowercase()
            node.getBoundsInScreen(rect)

            if (label.isNotEmpty()) {
                if (f.marker == null && label in AD_MARKERS) f.marker = Rect(rect)
                if (f.cta == null && label in CTA_LABELS) f.cta = Rect(rect)
                if (f.strongClose == null && (label in STRONG_CLOSE || SKIP_COUNTDOWN.matches(label))) {
                    f.strongClose = node
                }
                if (f.genericClose == null && label in GENERIC_CLOSE) f.genericClose = node
            }

            if (f.genericClose == null) {
                val id = node.viewIdResourceName?.lowercase()
                if (id != null && CLOSE_ID_HINTS.any { id.contains(it) }) f.genericClose = node
            }

            // Ikon kecil tanpa label di pojok atas (biasanya tombol "X").
            if (label.isEmpty() && node.isClickable) {
                val size = maxOf(rect.width(), rect.height())
                if (size in minSize..maxSize && rect.top < h * 0.2 && rect.bottom > 0) {
                    if (rect.left >= w * 0.65) {
                        if (f.cornerRight == null) f.cornerRight = node
                    } else if (rect.right <= w * 0.35) {
                        if (f.cornerLeft == null) f.cornerLeft = node
                    }
                }
            }

            for (i in node.childCount - 1 downTo 0) {
                node.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return f
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        var hops = 0
        while (target != null && !target.isClickable && hops < 4) {
            target = target.parent
            hops++
        }
        return target != null && target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun scheduleRecheck() {
        if (recheckPending || recheckLeft <= 0) return
        recheckPending = true
        handler.postDelayed(recheck, RECHECK_MS)
    }

    private fun resetAdState() {
        adSeenAt = 0L
        recheckLeft = 0
        recheckPending = false
        handler.removeCallbacks(recheck)
    }

    private fun dumpHeader(pkg: String): String {
        val dm = resources.displayMetrics
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return "Waktu: $time\nPaket: $pkg\nKelas jendela: $windowClass\nLayar: ${dm.widthPixels}x${dm.heightPixels}"
    }
}

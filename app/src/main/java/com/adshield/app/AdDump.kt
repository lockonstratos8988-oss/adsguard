package com.adshield.app

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/**
 * Perekam struktur layar (jenis elemen, id, teks, posisi, bisa-diklik) untuk diagnosis.
 * Hanya jalan setelah kamu menekan "Rekam layar iklan", disimpan di memori internal aplikasi,
 * dan baru keluar dari ponsel kalau kamu menekan "Bagikan hasil rekaman".
 */
object AdDump {
    private const val FILE = "screen_dump.txt"
    private const val SEPARATOR = "\n=====\n"
    private const val MAX_NODES = 250
    private const val KEEP = 2

    @Volatile
    var manualUntil = 0L

    @Volatile
    var savedThisSession = false

    fun arm(durationMs: Long) {
        manualUntil = System.currentTimeMillis() + durationMs
        savedThisSession = false
    }

    fun dump(root: AccessibilityNodeInfo, header: String): String {
        val sb = StringBuilder()
        sb.append(header).append('\n')
        val rect = Rect()
        var count = 0

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (count >= MAX_NODES) return
            count++
            node.getBoundsInScreen(rect)
            sb.append("  ".repeat(minOf(depth, 20)))
            sb.append(node.className ?: "?")
            node.viewIdResourceName?.let { sb.append(" id=").append(it) }
            if (node.isPassword) {
                sb.append(" text=[sandi disembunyikan]")
            } else {
                node.text?.let { sb.append(" text=\"").append(it.toString().take(60)).append('"') }
            }
            node.contentDescription?.let { sb.append(" desc=\"").append(it.toString().take(60)).append('"') }
            if (node.isClickable) sb.append(" clickable")
            sb.append(" [").append(rect.left).append(',').append(rect.top)
                .append(" - ").append(rect.right).append(',').append(rect.bottom).append("]\n")
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
        }

        visit(root, 0)
        return sb.toString()
    }

    @Synchronized
    fun save(context: Context, text: String) {
        val file = File(context.filesDir, FILE)
        val old = if (file.exists()) {
            file.readText().split(SEPARATOR).filter { it.isNotBlank() }
        } else {
            emptyList()
        }
        file.writeText((old + text).takeLast(KEEP).joinToString(SEPARATOR))
    }

    @Synchronized
    fun read(context: Context): String? {
        val file = File(context.filesDir, FILE)
        return if (file.exists() && file.length() > 0) file.readText() else null
    }
}

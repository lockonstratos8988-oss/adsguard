package com.adshield.app

import android.app.Application
import android.util.Log
import java.io.File
import java.util.Date

/**
 * Menyimpan jejak error yang membuat aplikasi/layanan berhenti ke filesDir/crash.txt,
 * supaya bisa dibagikan lewat tombol "Bagikan log error" di layar utama.
 */
class App : Application() {

    companion object {
        private const val CRASH_FILE = "crash.txt"

        fun readCrash(app: Application): String? {
            val f = File(app.filesDir, CRASH_FILE)
            return if (f.exists() && f.length() > 0) f.readText() else null
        }
    }

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val text = "Waktu: ${Date()}\nThread: ${thread.name}\n" + Log.getStackTraceString(error)
                File(filesDir, CRASH_FILE).writeText(text.take(8000))
            } catch (e: Throwable) {
                // tidak ada yang bisa dilakukan kalau menulis log pun gagal
            }
            previous?.uncaughtException(thread, error)
        }
    }
}

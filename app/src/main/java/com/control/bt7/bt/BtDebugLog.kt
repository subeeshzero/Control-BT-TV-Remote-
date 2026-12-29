package com.control.bt7.bt

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BtDebugLog {
    private const val MAX_LINES = 250
    private val lock = Any()
    private val lines = ArrayDeque<String>(MAX_LINES)
    private val listeners = LinkedHashSet<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(tag: String, message: String) {
        val entry = synchronized(lock) {
            val ts = timeFmt.format(Date())
            val line = "$ts [$tag] $message"
            if (lines.size >= MAX_LINES) {
                lines.removeFirst()
            }
            lines.addLast(line)
            line
        }
        if (entry.isNotEmpty()) {
            notifyListeners()
        }
    }

    fun getLogText(): String {
        synchronized(lock) {
            if (lines.isEmpty()) {
                return "Waiting for Bluetooth / Wi-Fi events...\n\nTry connecting or pairing your TV — every step appears here live."
            }
            return lines.joinToString("\n")
        }
    }

    fun getLineCount(): Int {
        synchronized(lock) {
            return lines.size
        }
    }

    fun buildShareableReport(header: String): String {
        val body = synchronized(lock) {
            if (lines.isEmpty()) "(no events recorded yet)" else lines.joinToString("\n")
        }
        return "$header\n----- LIVE LOG -----\n$body"
    }

    fun clear() {
        synchronized(lock) {
            lines.clear()
        }
        notifyListeners()
    }

    fun addListener(listener: () -> Unit) {
        synchronized(lock) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(lock) {
            listeners.remove(listener)
        }
    }

    private fun notifyListeners() {
        val snapshot = synchronized(lock) { listeners.toList() }
        if (snapshot.isEmpty()) return
        mainHandler.post {
            snapshot.forEach { cb ->
                try {
                    cb.invoke()
                } catch (_: Exception) {
                }
            }
        }
    }
}

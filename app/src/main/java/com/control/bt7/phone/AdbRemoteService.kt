package com.control.bt7.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.control.bt7.R
import com.control.bt7.adb.AdbClient
import com.control.bt7.adb.AdbCrypto
import com.control.bt7.bt.BtDebugLog
import java.io.File
import java.io.FileInputStream
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AdbRemoteService : Service() {

    companion object {
        const val ACTION_CONNECT = "com.control.bt7.ADB_CONNECT"
        const val ACTION_DISCONNECT = "com.control.bt7.ADB_DISCONNECT"
        const val ACTION_STOP_ALL = "com.control.bt7.STOP_ALL"
        const val ACTION_REPOST_NOTIFICATION = "com.control.bt7.ADB_REPOST_NOTIFICATION"
        const val EXTRA_IP = "extra_ip"

        const val BROADCAST_STATUS = "com.control.bt7.ADB_STATUS"
        const val EXTRA_CONNECTED = "extra_connected"
        const val EXTRA_WAITING_AUTH = "extra_waiting_auth"
        const val EXTRA_TV_NAME = "extra_tv_name"
        const val EXTRA_MESSAGE = "extra_message"

        private const val LEGACY_CHANNEL_ID = "control_bt_adb_channel"
        private const val CHANNEL_ID = "control_bt_adb_active_v2"
        private const val NOTIF_ID = 8001
        private const val REPOST_DELAY_MS = 2000L

        private const val POWER_COOLDOWN_MS = 2500L
        private const val HOLD_INITIAL_DELAY_MS = 320L
        private const val WATCHDOG_INTERVAL_MS = 5000L

        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        var currentIp: String? = null
            private set

        @Volatile
        var currentTvName: String? = null
            private set

        @Volatile
        private var activeClient: AdbClient? = null

        private val activeTransferCount = AtomicInteger(0)
        private const val REMOTE_TMP_APK = "/data/local/tmp/control_bt_install.apk"

        private val stateLock = Object()
        private val tapQueue = ArrayDeque<String>()

        @Volatile
        private var heldKeyCode: Int = 0

        @Volatile
        private var holdStartMs: Long = 0L

        @Volatile
        private var holdFirstDispatched: Boolean = false

        @Volatile
        private var lastPowerSentMs: Long = 0L

        fun connect(context: Context, ip: String) {
            val intent = Intent(context, AdbRemoteService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_IP, ip.trim())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun disconnect(context: Context) {
            val intent = Intent(context, AdbRemoteService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun stopAll(context: Context) {
            BluetoothMouseService.disconnect(context)
            disconnect(context)
        }

        /**
         * Starts a zero-backlog hold-to-repeat key (D-Pad / Volume / Backspace).
         * TV executes each step synchronously; releasing finger stops movement IMMEDIATELY!
         */
        fun startHoldKey(keyCode: Int) {
            if (!isConnected) return
            synchronized(stateLock) {
                tapQueue.clear()
                heldKeyCode = keyCode
                holdStartMs = SystemClock.uptimeMillis()
                holdFirstDispatched = false
                stateLock.notifyAll()
            }
        }

        fun stopHoldKey() {
            synchronized(stateLock) {
                heldKeyCode = 0
                holdFirstDispatched = false
                stateLock.notifyAll()
            }
        }

        fun sendKeyEvent(keyCode: Int) {
            if (!isConnected) return
            enqueueCommand("input keyevent $keyCode", dropIfFull = true)
        }

        /**
         * Strict 2.5-second cooldown prevents TV from toggling ON then immediately OFF!
         */
        fun sendPowerKey(): Boolean {
            if (!isConnected) return false
            val now = SystemClock.uptimeMillis()
            if (now - lastPowerSentMs < POWER_COOLDOWN_MS) {
                return false
            }
            lastPowerSentMs = now
            synchronized(stateLock) {
                heldKeyCode = 0
                tapQueue.clear()
                tapQueue.addLast("input keyevent 26")
                stateLock.notifyAll()
            }
            return true
        }

        fun openTvSettings() {
            if (!isConnected) return
            enqueueCommand("am start -a android.settings.SETTINGS >/dev/null 2>&1 || input keyevent 176", dropIfFull = false)
        }

        fun openWifiSettings() {
            if (!isConnected) return
            enqueueCommand("am start -a android.settings.WIFI_SETTINGS >/dev/null 2>&1 || am start -a android.settings.SETTINGS >/dev/null 2>&1", dropIfFull = false)
        }

        fun openBluetoothSettings() {
            if (!isConnected) return
            enqueueCommand("am start -a android.settings.BLUETOOTH_SETTINGS >/dev/null 2>&1 || am start -a android.settings.SETTINGS >/dev/null 2>&1", dropIfFull = false)
        }

        fun openTvApps() {
            if (!isConnected) return
            val cmd = "if pm path com.google.android.tvlauncher >/dev/null 2>&1 || pm path com.google.android.apps.tv.launcherx >/dev/null 2>&1; then input keyevent 284; else am start -a android.settings.APPLICATION_SETTINGS >/dev/null 2>&1; fi"
            enqueueCommand(cmd, dropIfFull = false)
        }

        fun openInstalledAppsSettings() {
            if (!isConnected) return
            enqueueCommand("am start -a android.settings.APPLICATION_SETTINGS >/dev/null 2>&1", dropIfFull = false)
        }

        fun launchYouTube() {
            if (!isConnected) return
            enqueueCommand("monkey -p com.google.android.youtube.tv -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || am start -a android.intent.action.VIEW -d https://www.youtube.com >/dev/null 2>&1", dropIfFull = false)
        }

        fun sendText(rawText: String) {
            if (!isConnected || rawText.isEmpty()) return
            val sb = StringBuilder()
            for (ch in rawText) {
                when (ch) {
                    ' ' -> sb.append("%s")
                    '\'', '"', ';', '&', '|', '$', '`', '(', ')', '<', '>', '\\', '*', '?', '[', ']', '!', '#', '~' -> {
                        sb.append('\\').append(ch)
                    }
                    '\n' -> {
                        if (sb.isNotEmpty()) {
                            enqueueCommand("input text $sb", dropIfFull = false)
                            sb.clear()
                        }
                        enqueueCommand("input keyevent 66", dropIfFull = false)
                    }
                    else -> sb.append(ch)
                }
            }
            if (sb.isNotEmpty()) {
                enqueueCommand("input text $sb", dropIfFull = false)
            }
        }

        private fun enqueueCommand(cmd: String, dropIfFull: Boolean) {
            synchronized(stateLock) {
                if (dropIfFull) {
                    while (tapQueue.size >= 2) {
                        tapQueue.removeFirst()
                    }
                } else if (tapQueue.size >= 16) {
                    tapQueue.removeFirst()
                }
                tapQueue.addLast(cmd)
                stateLock.notifyAll()
            }
        }

        private fun sanitizePkg(pkg: String): String {
            return pkg.trim().filter { it.isLetterOrDigit() || it == '.' || it == '_' }
        }

        data class TvAppRaw(
            val packageName: String,
            val tvLabel: String?
        )

        private fun parsePackagesFromActivityLines(lines: List<String>): Set<String> {
            val out = LinkedHashSet<String>()
            for (raw in lines) {
                val line = raw.trim()
                val slash = line.indexOf('/')
                if (slash > 0) {
                    val beforeSlash = line.substring(0, slash).trim()
                    val pkg = beforeSlash.substringAfterLast(' ').trim()
                    if (pkg.contains('.') && !pkg.contains(':') && !pkg.contains('=')) {
                        out.add(pkg)
                    }
                }
            }
            return out
        }

        fun listUserAppsLive(): List<TvAppRaw> {
            val client = activeClient
            if (!isConnected || client == null || !client.isConnected()) {
                throw IllegalStateException("Wi-Fi TV is not connected")
            }
            activeTransferCount.incrementAndGet()
            try {
                // Single fast live query: enabled 3rd-party packages + launchable activities + HOME launchers
                val queryCmd =
                    "echo ===P===; pm list packages -3 -e; " +
                    "echo ===L===; " +
                    "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER 2>/dev/null; " +
                    "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER 2>/dev/null; " +
                    "echo ===H===; " +
                    "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null"
                val raw = client.execCommandOutput(queryCmd, timeoutMs = 15_000L)

                val thirdParty = ArrayList<String>()
                val launchLines = ArrayList<String>()
                val homeLines = ArrayList<String>()
                var section = ""
                for (line in raw.lineSequence()) {
                    val t = line.trim()
                    when (t) {
                        "===P===" -> section = "P"
                        "===L===" -> section = "L"
                        "===H===" -> section = "H"
                        else -> when (section) {
                            "P" -> if (t.startsWith("package:")) {
                                val p = t.removePrefix("package:").trim()
                                if (p.isNotEmpty()) thirdParty.add(p)
                            }
                            "L" -> if (t.isNotEmpty()) launchLines.add(t)
                            "H" -> if (t.isNotEmpty()) homeLines.add(t)
                        }
                    }
                }

                val distinctThirdParty = thirdParty.distinct()
                val homeSet = parsePackagesFromActivityLines(homeLines)
                var launchSet = parsePackagesFromActivityLines(launchLines)

                // Fallback for older TVs without `cmd package query-activities`
                if (launchSet.isEmpty() && distinctThirdParty.isNotEmpty()) {
                    val safeList = distinctThirdParty.map { sanitizePkg(it) }.filter { it.isNotEmpty() }
                    if (safeList.isNotEmpty()) {
                        val checkCmd = safeList.joinToString("; ") { p ->
                            "pm resolve-activity --brief $p 2>/dev/null | grep -q '/' && echo OK:$p"
                        }
                        val fbOut = try {
                            client.execCommandOutput(checkCmd, timeoutMs = 12_000L)
                        } catch (_: Exception) {
                            ""
                        }
                        val fbSet = fbOut.lineSequence()
                            .map { it.trim() }
                            .filter { it.startsWith("OK:") }
                            .map { it.removePrefix("OK:").trim() }
                            .toSet()
                        if (fbSet.isNotEmpty()) {
                            launchSet = fbSet
                        }
                    }
                }

                // Keep only genuinely launchable user apps (excludes background-only services & HOME launchers!)
                val filteredPkgs = when {
                    launchSet.isNotEmpty() -> {
                        val strict = distinctThirdParty.filter { pkg ->
                            pkg in launchSet && pkg !in homeSet
                        }
                        if (strict.isNotEmpty()) strict else distinctThirdParty.filter { it !in homeSet }
                    }
                    else -> distinctThirdParty.filter { it !in homeSet }
                }.sorted()

                if (filteredPkgs.isEmpty()) return emptyList()

                // Fetch live nonLocalizedLabel straight from TV dumpsys (single fast command, ZERO phone cache!)
                val labelMap = HashMap<String, String>()
                val labelCmd = filteredPkgs.joinToString("; ") { p ->
                    val sp = sanitizePkg(p)
                    "echo LBL:$sp|\$(dumpsys package $sp 2>/dev/null | grep -m1 'nonLocalizedLabel=')"
                }
                val lblRaw = try {
                    client.execCommandOutput(labelCmd, timeoutMs = 12_000L)
                } catch (_: Exception) {
                    ""
                }
                val lblRegex = Regex("nonLocalizedLabel=(.+?)(?:\\s+(?:icon|banner|logo|roundIcon|theme|flags|labelRes)=|$)")
                for (line in lblRaw.lineSequence()) {
                    val t = line.trim()
                    if (!t.startsWith("LBL:")) continue
                    val sep = t.indexOf('|')
                    if (sep <= 4) continue
                    val pkg = t.substring(4, sep).trim()
                    val dumpLine = t.substring(sep + 1)
                    val m = lblRegex.find(dumpLine)
                    val found = m?.groupValues?.getOrNull(1)?.trim().orEmpty()
                    if (found.isNotEmpty() && !found.equals("null", ignoreCase = true)) {
                        labelMap[pkg] = found
                    }
                }

                return filteredPkgs.map { pkg -> TvAppRaw(pkg, labelMap[pkg]) }
            } finally {
                activeTransferCount.decrementAndGet()
            }
        }

        fun launchPackage(packageName: String): Boolean {
            val safe = sanitizePkg(packageName)
            if (safe.isEmpty() || !isConnected) return false
            val cmd = "monkey -p $safe -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || monkey -p $safe -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1"
            enqueueCommand(cmd, dropIfFull = false)
            return true
        }

        fun forceStopPackage(packageName: String): Boolean {
            val safe = sanitizePkg(packageName)
            val client = activeClient
            if (safe.isEmpty() || !isConnected || client == null || !client.isConnected()) return false
            return try {
                client.execCommandOutput("am force-stop $safe", timeoutMs = 8_000L)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun uninstallPackage(packageName: String): Pair<Boolean, String> {
            val safe = sanitizePkg(packageName)
            val client = activeClient
            if (safe.isEmpty() || !isConnected || client == null || !client.isConnected()) {
                return Pair(false, "TV is not connected over Wi-Fi")
            }
            activeTransferCount.incrementAndGet()
            try {
                val out = client.execCommandOutput("pm uninstall $safe", timeoutMs = 35_000L)
                return if (out.contains("Success", ignoreCase = true)) {
                    Pair(true, "Uninstall Success")
                } else {
                    val reason = out.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "Uninstall failed"
                    Pair(false, reason)
                }
            } catch (e: Exception) {
                return Pair(false, e.message ?: "Uninstall failed")
            } finally {
                activeTransferCount.decrementAndGet()
            }
        }

        fun installApkFile(
            apkFile: File,
            onProgress: (stage: String, percent: Int, sentBytes: Long, totalBytes: Long) -> Unit
        ): Pair<Boolean, String> {
            val client = activeClient
            if (!isConnected || client == null || !client.isConnected()) {
                return Pair(false, "TV is not connected over Wi-Fi")
            }
            if (!apkFile.exists() || apkFile.length() <= 0L) {
                return Pair(false, "APK file is empty or unreadable")
            }
            val total = apkFile.length()
            activeTransferCount.incrementAndGet()
            var pushedToTv = false
            try {
                onProgress("sending", 0, 0L, total)
                FileInputStream(apkFile).use { fis ->
                    client.pushFile(fis, total, REMOTE_TMP_APK) { sent, tot ->
                        val pct = if (tot > 0L) ((sent * 100L) / tot).toInt().coerceIn(0, 100) else 0
                        onProgress("sending", pct, sent, tot)
                    }
                }
                pushedToTv = true

                onProgress("installing", -1, total, total)
                val out = client.execCommandOutput("pm install -r -t $REMOTE_TMP_APK", timeoutMs = 180_000L)
                return if (out.contains("Success", ignoreCase = true)) {
                    Pair(true, "App installed")
                } else {
                    Pair(false, mapInstallError(out))
                }
            } catch (e: Exception) {
                return Pair(false, e.message?.takeIf { it.isNotBlank() } ?: "Install failed")
            } finally {
                if (pushedToTv) {
                    try {
                        client.execCommandOutput("rm -f $REMOTE_TMP_APK", timeoutMs = 6_000L)
                    } catch (_: Exception) {
                    }
                }
                activeTransferCount.decrementAndGet()
            }
        }

        private fun mapInstallError(rawOutput: String): String {
            val upper = rawOutput.uppercase()
            return when {
                upper.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") ||
                    upper.contains("INCONSISTENT_CERTIFICATES") ->
                    "Signature mismatch. Uninstall the old app from TV Apps list first, then install again."

                upper.contains("INSTALL_FAILED_VERSION_DOWNGRADE") ->
                    "Older version detected. Uninstall the existing app first, then install."

                upper.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") ->
                    "TV storage is full. Free up space on TV and try again."

                upper.contains("INSTALL_FAILED_NO_MATCHING_ABIS") ->
                    "This APK is not compatible with your TV processor."

                upper.contains("INSTALL_FAILED_OLDER_SDK") ->
                    "This app requires a newer Android TV version."

                upper.contains("INSTALL_PARSE_FAILED") || upper.contains("INSTALL_FAILED_INVALID_APK") ->
                    "Invalid or corrupted APK file."

                upper.contains("INSTALL_FAILED_USER_RESTRICTED") ->
                    "Install blocked by TV settings (Check Install via USB / Verify apps)."

                else -> {
                    val clean = rawOutput.lineSequence()
                        .map { it.trim() }
                        .firstOrNull { it.isNotEmpty() && !it.startsWith("pkg:") }
                    clean ?: "Install failed on TV"
                }
            }
        }
    }

    private val workerExecutor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(false)

    private lateinit var crypto: AdbCrypto

    @Volatile
    private var adbClient: AdbClient? = null
    private val serviceHandler = Handler(Looper.getMainLooper())
    private var repostNotifRunnable: Runnable? = null
    @Volatile
    private var lastNotifStatusText: String = "Wi-Fi TV Remote active"
    private var wakeLock: PowerManager.WakeLock? = null

    private fun cancelRepostNotif() {
        repostNotifRunnable?.let { serviceHandler.removeCallbacks(it) }
        repostNotifRunnable = null
    }

    private fun acquireWakeLockSafe() {
        try {
            val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ControlBT:WifiRemoteWakeLock")
                ?.apply { setReferenceCounted(false) }
                ?.also { wakeLock = it }
            wl?.acquire(4L * 60L * 60L * 1000L)
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLockSafe() {
        try {
            wakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        } catch (_: Exception) {
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        crypto = AdbCrypto(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val ip = intent.getStringExtra(EXTRA_IP)?.trim().orEmpty()
                if (ip.isNotEmpty()) {
                    startForegroundCompat("Connecting to $ip...")
                    connectToTv(ip)
                }
            }

            ACTION_STOP_ALL -> {
                BluetoothMouseService.disconnect(this)
                shutdownCleanly("Disconnected")
            }

            ACTION_DISCONNECT -> {
                shutdownCleanly("Disconnected")
            }

            ACTION_REPOST_NOTIFICATION -> {
                if (running.get()) {
                    BtDebugLog.log("SVC", "Wi-Fi notification swiped -> reposting in ${REPOST_DELAY_MS}ms")
                    cancelRepostNotif()
                    val task = Runnable {
                        repostNotifRunnable = null
                        if (running.get()) {
                            startForegroundCompat(lastNotifStatusText, forceNotify = true)
                        }
                    }
                    repostNotifRunnable = task
                    serviceHandler.postDelayed(task, REPOST_DELAY_MS)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        BluetoothMouseService.shutdown(this)
        shutdownCleanly("Disconnected")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        shutdownCleanly("Disconnected")
        super.onDestroy()
    }

    private fun connectToTv(ip: String) {
        adbClient?.close()
        adbClient = null
        isConnected = false
        synchronized(stateLock) {
            tapQueue.clear()
            heldKeyCode = 0
            holdFirstDispatched = false
        }
        running.set(true)
        currentIp = ip

        notifyUi(connected = false, waitingAuth = false, tvName = null, message = "Connecting to $ip...")

        workerExecutor.execute {
            val client = AdbClient(crypto)
            adbClient = client
            try {
                client.connect(
                    host = ip,
                    port = AdbClient.ADB_PORT,
                    onWaitingApproval = {
                        startForegroundCompat("Check TV: Allow USB debugging?")
                        notifyUi(
                            connected = false,
                            waitingAuth = true,
                            tvName = null,
                            message = "On TV: Tick 'Always allow' & press OK"
                        )
                    },
                    onDisconnected = { reason ->
                        if (running.get()) {
                            shutdownCleanly(reason)
                        }
                    }
                )

                activeClient = client
                isConnected = true
                currentTvName = client.deviceName
                startForegroundCompat("Connected • ${client.deviceName} ($ip)")
                notifyUi(
                    connected = true,
                    waitingAuth = false,
                    tvName = client.deviceName,
                    message = ip
                )

                // Synchronized Command + Zero-Backlog Hold + TV Power-Off Watchdog Loop
                var lastActivityMs = SystemClock.uptimeMillis()
                var consecutivePingFails = 0

                while (running.get() && client.isConnected()) {
                    var nextCmd: String? = null
                    var waitMs = WATCHDOG_INTERVAL_MS

                    synchronized(stateLock) {
                        if (tapQueue.isNotEmpty()) {
                            nextCmd = tapQueue.removeFirst()
                        } else if (heldKeyCode != 0) {
                            if (!holdFirstDispatched) {
                                holdFirstDispatched = true
                                nextCmd = "input keyevent $heldKeyCode"
                            } else {
                                val elapsed = SystemClock.uptimeMillis() - holdStartMs
                                if (elapsed >= HOLD_INITIAL_DELAY_MS) {
                                    nextCmd = "input keyevent $heldKeyCode"
                                } else {
                                    waitMs = (HOLD_INITIAL_DELAY_MS - elapsed).coerceAtLeast(15L)
                                }
                            }
                        }

                        if (nextCmd == null && running.get()) {
                            try {
                                stateLock.wait(waitMs)
                            } catch (_: InterruptedException) {
                                return@execute
                            }
                        }
                    }

                    if (!running.get() || !client.isConnected()) break

                    val cmd = nextCmd
                    if (cmd != null) {
                        val ok = client.runShellCommandSync(cmd, timeoutMs = 1500L)
                        lastActivityMs = SystemClock.uptimeMillis()
                        if (ok) {
                            consecutivePingFails = 0
                        }
                        // Tiny breath during hold so TV UI renders each step smoothly
                        if (heldKeyCode != 0) {
                            try {
                                Thread.sleep(25L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    } else {
                        // Idle Watchdog: Detect if TV main power switch was turned off (paused during APK transfer/install!)
                        val now = SystemClock.uptimeMillis()
                        if (now - lastActivityMs >= WATCHDOG_INTERVAL_MS) {
                            lastActivityMs = now
                            if (activeTransferCount.get() > 0) {
                                consecutivePingFails = 0
                            } else {
                                val alive = client.ping(timeoutMs = 3500L)
                                if (alive) {
                                    consecutivePingFails = 0
                                } else {
                                    consecutivePingFails++
                                    if (consecutivePingFails >= 2) {
                                        shutdownCleanly("TV turned off • Auto-disconnected")
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    val err = when {
                        e.message?.contains("ECONNREFUSED", true) == true -> "TV refused port 5555 (Check USB Debugging)"
                        e.message?.contains("timed out", true) == true -> "Connection timed out — check TV IP / Hotspot"
                        else -> "Failed to connect to $ip"
                    }
                    shutdownCleanly(err)
                }
            }
        }
    }

    private fun shutdownCleanly(reason: String) {
        val wasRunning = running.getAndSet(false) || isConnected
        isConnected = false
        currentTvName = null

        synchronized(stateLock) {
            tapQueue.clear()
            heldKeyCode = 0
            holdFirstDispatched = false
            stateLock.notifyAll()
        }

        val clientRef = adbClient
        adbClient = null
        activeClient = null
        if (clientRef != null) {
            workerExecutor.execute {
                try {
                    clientRef.close()
                } catch (_: Exception) {
                }
            }
        }

        if (wasRunning) {
            notifyUi(connected = false, waitingAuth = false, tvName = null, message = reason)
        }

        cancelRepostNotif()
        releaseWakeLockSafe()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun notifyUi(connected: Boolean, waitingAuth: Boolean, tvName: String?, message: String) {
        val intent = Intent(BROADCAST_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_CONNECTED, connected)
            putExtra(EXTRA_WAITING_AUTH, waitingAuth)
            putExtra(EXTRA_TV_NAME, tvName)
            putExtra(EXTRA_MESSAGE, message)
        }
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val nm = getSystemService(NotificationManager::class.java) ?: return
                try {
                    nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
                } catch (_: Exception) {
                }
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Control BT-Wi-Fi Remote",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Active Direct Hotspot / Wi-Fi TV Remote with Stop button"
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(channel)
            } catch (_: Exception) {
            }
        }
    }

    private fun startForegroundCompat(statusText: String, forceNotify: Boolean = false) {
        cancelRepostNotif()
        lastNotifStatusText = statusText
        try {
            val openIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, PhoneRemoteActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val disconnectIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, AdbRemoteService::class.java).apply { action = ACTION_DISCONNECT },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val repostIntent = PendingIntent.getService(
                this,
                2,
                Intent(this, AdbRemoteService::class.java).apply { action = ACTION_REPOST_NOTIFICATION },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif_remote)
                .setContentTitle("Control BT-Wi-Fi • Wi-Fi")
                .setContentText(statusText)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(openIntent)
                .setDeleteIntent(repostIntent)
                .addAction(0, "Disconnect", disconnectIntent)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    ServiceCompat.startForeground(
                        this,
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    )
                } catch (_: Exception) {
                    ServiceCompat.startForeground(
                        this,
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                }
            } else {
                startForeground(NOTIF_ID, notification)
            }
            if (forceNotify) {
                try {
                    getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification)
                } catch (_: Exception) {
                }
            }
            acquireWakeLockSafe()
        } catch (e: Exception) {
            BtDebugLog.log("SVC", "Wi-Fi startForeground err: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

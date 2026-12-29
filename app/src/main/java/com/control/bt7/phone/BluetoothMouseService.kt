package com.control.bt7.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.control.bt7.R
import com.control.bt7.bt.BluetoothMouseController
import com.control.bt7.bt.BtDebugLog

class BluetoothMouseService : Service() {

    companion object {
        const val ACTION_PREPARE = "com.control.bt7.BT_MOUSE_PREPARE"
        const val ACTION_START_PAIRING_MODE = "com.control.bt7.BT_START_PAIRING_MODE"
        const val ACTION_HARD_RESET = "com.control.bt7.BT_HARD_RESET"
        const val ACTION_CONNECT = "com.control.bt7.BT_MOUSE_CONNECT"
        const val ACTION_DISCONNECT = "com.control.bt7.BT_MOUSE_DISCONNECT"
        const val ACTION_SHUTDOWN = "com.control.bt7.BT_MOUSE_SHUTDOWN"
        const val ACTION_CLEAR_TV_CONNECT_WAIT = "com.control.bt7.BT_CLEAR_TV_WAIT"
        const val ACTION_CLEAR_PAIRING_MODE = "com.control.bt7.BT_CLEAR_PAIRING_MODE"
        const val ACTION_CLEAR_REPAIR_WAIT = "com.control.bt7.BT_CLEAR_REPAIR_WAIT"
        const val ACTION_REPOST_NOTIFICATION = "com.control.bt7.BT_REPOST_NOTIFICATION"
        const val EXTRA_ADDRESS = "extra_bt_address"

        const val BROADCAST_BT_STATUS = "com.control.bt7.BROADCAST_BT_MOUSE_STATUS"
        const val EXTRA_CONNECTED = "extra_connected"
        const val EXTRA_CONNECTING = "extra_connecting"
        const val EXTRA_PAIRING_MODE = "extra_pairing_mode"
        const val EXTRA_DEVICE_NAME = "extra_device_name"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_SUGGEST_TV_CONNECT = "extra_suggest_tv_connect"
        const val EXTRA_SUGGEST_REPAIR = "extra_suggest_repair"

        private const val LEGACY_CHANNEL_ID = "control_bt_mouse_channel"
        private const val CHANNEL_ID = "control_bt_mouse_active_v2"
        private const val NOTIF_ID = 8002
        private const val REPOST_DELAY_MS = 2000L
        private const val POWER_COOLDOWN_MS = 2500L

        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        var isConnecting: Boolean = false
            private set

        @Volatile
        var isPairingMode: Boolean = false
            private set

        @Volatile
        var currentDeviceName: String? = null
            private set

        @Volatile
        var currentDeviceAddress: String? = null
            private set

        @Volatile
        var isHidRegistered: Boolean = false
            private set

        @Volatile
        var lastStatusMessage: String = "Tap Bluetooth icon to connect"
            private set

        @Volatile
        var pendingSuggestTvConnect: Boolean = false
            private set

        @Volatile
        var pendingSuggestRepair: Boolean = false
            private set

        @Volatile
        private var lastBtPowerSentMs: Long = 0L

        @Volatile
        private var instance: BluetoothMouseService? = null

        fun prepare(context: Context) {
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_PREPARE
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        @Volatile
        private var lastPairingStartMs: Long = 0L

        fun startPairingMode(context: Context) {
            val now = SystemClock.uptimeMillis()
            if (isPairingMode && (now - lastPairingStartMs) < 1200L) {
                return
            }
            lastPairingStartMs = now
            isPairingMode = true
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_START_PAIRING_MODE
            }
            startCompat(context, intent)
        }

        fun hardReset(context: Context, reconnectAddress: String? = null) {
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_HARD_RESET
                if (!reconnectAddress.isNullOrBlank()) {
                    putExtra(EXTRA_ADDRESS, reconnectAddress)
                }
            }
            startCompat(context, intent)
        }

        fun connect(context: Context, address: String) {
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_ADDRESS, address)
            }
            startCompat(context, intent)
        }

        fun disconnect(context: Context) {
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun shutdown(context: Context) {
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_SHUTDOWN
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun clearTvConnectWait(context: Context) {
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_CLEAR_TV_CONNECT_WAIT
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun clearPairingMode(context: Context) {
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_CLEAR_PAIRING_MODE
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun clearRepairPrompt(context: Context) {
            pendingSuggestRepair = false
            val intent = Intent(context, BluetoothMouseService::class.java).apply {
                action = ACTION_CLEAR_REPAIR_WAIT
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun disconnectForUnpair(address: String) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
            val svc = instance ?: return
            if (currentDeviceAddress == address) {
                isConnected = false
                isConnecting = false
                currentDeviceName = null
                currentDeviceAddress = null
                pendingSuggestTvConnect = false
                pendingSuggestRepair = false
            }
            try {
                svc.controller?.disconnectAddressIfConnected(address)
            } catch (_: Exception) {
            }
        }

        private fun startCompat(context: Context, intent: Intent) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                try {
                    context.startService(intent)
                } catch (_: Exception) {
                }
            }
        }

        fun sendMouseMove(dx: Int, dy: Int, wheel: Int = 0) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                instance?.controller?.sendMouseMove(dx, dy, wheel)
            }
        }

        fun sendLeftClick() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                instance?.controller?.sendMouseClick(0x01)
            }
        }

        fun sendRightClick() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                instance?.controller?.sendMouseClick(0x02)
            }
        }

        fun sendPowerKey(): Boolean {
            if (!isConnected || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            val now = SystemClock.uptimeMillis()
            if (now - lastBtPowerSentMs < POWER_COOLDOWN_MS) return false
            lastBtPowerSentMs = now
            instance?.controller?.sendConsumerKey(BluetoothMouseController.CONSUMER_POWER)
            return true
        }

        fun sendRemoteKey(key: String) {
            if (!isConnected || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
            val ctrl = instance?.controller ?: return
            when (key) {
                "UP" -> ctrl.sendKey(BluetoothMouseController.KEY_UP)
                "DOWN" -> ctrl.sendKey(BluetoothMouseController.KEY_DOWN)
                "LEFT" -> ctrl.sendKey(BluetoothMouseController.KEY_LEFT)
                "RIGHT" -> ctrl.sendKey(BluetoothMouseController.KEY_RIGHT)
                "OK" -> ctrl.sendKey(BluetoothMouseController.KEY_ENTER)
                "BACK" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_BACK)
                "HOME" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_HOME)
                "SETTINGS" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_MENU)
                "QUICK_SETTINGS" -> ctrl.sendKey(BluetoothMouseController.KEY_N, BluetoothMouseController.MOD_META)
                "SETTINGS_META_I" -> ctrl.sendKey(BluetoothMouseController.KEY_I, BluetoothMouseController.MOD_META)
                "APPS" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_APP_LAUNCHER)
                "VOL_UP" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_VOL_UP)
                "VOL_DOWN" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_VOL_DOWN)
                "MUTE" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_MUTE)
                "PLAY_PAUSE" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_PLAY_PAUSE)
                "NEXT" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_NEXT)
                "PREV" -> ctrl.sendConsumerKey(BluetoothMouseController.CONSUMER_PREV)
                "BACKSPACE" -> ctrl.sendKey(BluetoothMouseController.KEY_BACKSPACE)
                "ENTER" -> ctrl.sendKey(BluetoothMouseController.KEY_ENTER)
            }
        }

        fun sendText(text: String) {
            if (!isConnected || text.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
            instance?.controller?.sendText(text)
        }
    }

    private var controller: BluetoothMouseController? = null
    private var inForeground = false
    private var btReceiverRegistered = false
    private var isShutDown = false
    private val serviceHandler = Handler(Looper.getMainLooper())
    private var deferredStopRunnable: Runnable? = null
    private var repostNotifRunnable: Runnable? = null
    @Volatile
    private var lastNotifStatusText: String = "Bluetooth Remote active"
    private var wakeLock: PowerManager.WakeLock? = null

    private fun isNotificationActiveState(): Boolean {
        return !isShutDown && (isConnected || isConnecting || isPairingMode || pendingSuggestTvConnect)
    }

    private fun cancelRepostNotif() {
        repostNotifRunnable?.let { serviceHandler.removeCallbacks(it) }
        repostNotifRunnable = null
    }

    private fun acquireWakeLockSafe() {
        try {
            val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ControlBT:BtRemoteWakeLock")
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

    private val btSystemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    BtDebugLog.log("SYS", "BT_ADAPTER_STATE=$state")
                    if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                        controller?.onBluetoothAdapterStateChanged(false)
                    } else if (state == BluetoothAdapter.STATE_ON) {
                        controller?.onBluetoothAdapterStateChanged(true)
                    }
                }

                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val devLabel = try { device?.name ?: device?.address ?: "?" } catch (_: Exception) { "?" }
                    val ev = if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED) "ACL_CONNECTED" else "ACL_DISCONNECTED"
                    BtDebugLog.log("SYS", "$ev <- $devLabel")
                }

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    if (device != null) {
                        val stateName = when (bondState) {
                            BluetoothDevice.BOND_BONDING -> "BONDING"
                            BluetoothDevice.BOND_BONDED -> "BONDED"
                            BluetoothDevice.BOND_NONE -> "NONE"
                            else -> bondState.toString()
                        }
                        val prevState = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                        val devLabel = try { device.name ?: device.address } catch (_: Exception) { device.address }
                        BtDebugLog.log("SYS", "BOND_STATE $devLabel: $prevState -> $stateName")
                        when (bondState) {
                            BluetoothDevice.BOND_BONDING -> {
                                controller?.onDeviceBonding(device)
                            }

                            BluetoothDevice.BOND_BONDED -> {
                                val accepted = controller?.onDeviceBonded(device) == true
                                if (accepted) {
                                    getSharedPreferences("control_bt_v10_prefs", MODE_PRIVATE)
                                        .edit()
                                        .putString("last_bt_addr", device.address)
                                        .apply()
                                }
                            }

                            BluetoothDevice.BOND_NONE -> {
                                // Clear stale saved last_bt_addr immediately if this device was unpaired!
                                val prefs = getSharedPreferences("control_bt_v10_prefs", MODE_PRIVATE)
                                if (prefs.getString("last_bt_addr", null) == device.address) {
                                    prefs.edit().remove("last_bt_addr").apply()
                                    BtDebugLog.log("SVC", "Cleared stale last_bt_addr for unpaired $devLabel")
                                }
                                if (currentDeviceAddress == device.address) {
                                    currentDeviceAddress = null
                                }
                                pendingSuggestTvConnect = false
                                pendingSuggestRepair = false
                                controller?.onDeviceUnbonded(device)
                                notifyUi(
                                    isConnected,
                                    isConnecting,
                                    isPairingMode,
                                    currentDeviceName,
                                    lastStatusMessage,
                                    suggestTvConnect = false,
                                    suggestRepair = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        registerBtSystemReceiver()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                controller = BluetoothMouseController(
                    this,
                    object : BluetoothMouseController.Listener {
                        override fun onStatusChanged(
                            connected: Boolean,
                            connecting: Boolean,
                            pairingMode: Boolean,
                            deviceName: String?,
                            message: String,
                            suggestTvConnect: Boolean,
                            suggestRepair: Boolean
                        ) {
                            isConnected = connected
                            isConnecting = connecting
                            isPairingMode = pairingMode
                            isHidRegistered = controller?.isHidRegistered() == true
                            currentDeviceName = if (connected || connecting || pairingMode || suggestRepair) deviceName else null
                            if (!connected && !connecting) {
                                currentDeviceAddress = null
                            } else if (connected) {
                                val prefs = getSharedPreferences("control_bt_v10_prefs", MODE_PRIVATE)
                                currentDeviceAddress = prefs.getString("last_bt_addr", currentDeviceAddress)
                            }
                            lastStatusMessage = message
                            if (connected || connecting || pairingMode) {
                                pendingSuggestTvConnect = false
                                pendingSuggestRepair = false
                            } else if (suggestRepair) {
                                pendingSuggestTvConnect = false
                                pendingSuggestRepair = true
                            } else if (suggestTvConnect) {
                                pendingSuggestRepair = false
                                pendingSuggestTvConnect = true
                            } else if (message == "Disconnected") {
                                pendingSuggestTvConnect = false
                                pendingSuggestRepair = false
                            }
                            notifyUi(connected, connecting, pairingMode, deviceName, message, suggestTvConnect, suggestRepair)

                            if (connected) {
                                startForegroundSafe("Bluetooth • ${deviceName ?: "TV"}")
                            } else if (connecting) {
                                startForegroundSafe(message)
                            } else if (pairingMode) {
                                startForegroundSafe("Pairing Ready • Pair from TV now")
                            } else if (suggestTvConnect || pendingSuggestTvConnect) {
                                // Keep HID service awake while TV Connect Help Dialog is open!
                                startForegroundSafe("Ready • Connect from TV Settings")
                            } else if (inForeground) {
                                cancelRepostNotif()
                                try {
                                    ServiceCompat.stopForeground(
                                        this@BluetoothMouseService,
                                        ServiceCompat.STOP_FOREGROUND_REMOVE
                                    )
                                    getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
                                    releaseWakeLockSafe()
                                    inForeground = false
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun registerBtSystemReceiver() {
        if (btReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            ContextCompat.registerReceiver(
                this,
                btSystemReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            btReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            notifyUi(false, false, false, null, "Bluetooth requires Android 9+")
            stopSelf()
            return START_NOT_STICKY
        }

        intent?.action?.let { actName ->
            val shortAct = actName.substringAfterLast('.')
            val extraAddr = intent.getStringExtra(EXTRA_ADDRESS)
            BtDebugLog.log("SVC", "cmd=$shortAct${if (!extraAddr.isNullOrBlank()) " ($extraAddr)" else ""}")
        }
        if (intent?.action != ACTION_DISCONNECT &&
            intent?.action != ACTION_SHUTDOWN &&
            intent?.action != ACTION_REPOST_NOTIFICATION
        ) {
            deferredStopRunnable?.let { serviceHandler.removeCallbacks(it) }
            deferredStopRunnable = null
            isShutDown = false
        }
        when (intent?.action) {
            ACTION_PREPARE -> {
                controller?.prepareAndRegister(forceRefresh = false)
            }

            ACTION_START_PAIRING_MODE -> {
                startForegroundSafe("Pairing Ready • Pair from TV now")
                controller?.enterPairingMode()
            }

            ACTION_HARD_RESET -> {
                startForegroundSafe("Resetting Bluetooth...")
                val addr = intent.getStringExtra(EXTRA_ADDRESS)
                controller?.hardResetAndReconnect(addr)
            }

            ACTION_CONNECT -> {
                startForegroundSafe("Connecting Bluetooth...")
                val addr = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
                if (addr.isNotBlank()) {
                    currentDeviceAddress = addr
                    controller?.connectToAddress(addr)
                }
            }

            ACTION_CLEAR_TV_CONNECT_WAIT -> {
                pendingSuggestTvConnect = false
                controller?.clearTvConnectWait()
                if (!isConnected && !isConnecting && !isPairingMode && inForeground) {
                    cancelRepostNotif()
                    try {
                        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
                        releaseWakeLockSafe()
                        inForeground = false
                    } catch (_: Exception) {
                    }
                }
            }

            ACTION_CLEAR_PAIRING_MODE -> {
                isPairingMode = false
                controller?.clearPairingMode()
                if (!isConnected && !isConnecting && !isPairingMode && !pendingSuggestTvConnect && inForeground) {
                    cancelRepostNotif()
                    try {
                        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
                        releaseWakeLockSafe()
                        inForeground = false
                    } catch (_: Exception) {
                    }
                }
            }

            ACTION_REPOST_NOTIFICATION -> {
                if (isNotificationActiveState()) {
                    BtDebugLog.log("SVC", "BT notification swiped -> reposting in ${REPOST_DELAY_MS}ms")
                    cancelRepostNotif()
                    val task = Runnable {
                        repostNotifRunnable = null
                        if (isNotificationActiveState()) {
                            startForegroundSafe(lastNotifStatusText, forceNotify = true)
                        }
                    }
                    repostNotifRunnable = task
                    serviceHandler.postDelayed(task, REPOST_DELAY_MS)
                }
            }

            ACTION_CLEAR_REPAIR_WAIT -> {
                pendingSuggestRepair = false
                controller?.clearRepairPrompt()
            }

            ACTION_DISCONNECT -> {
                disconnectGracefully("Disconnected")
            }

            ACTION_SHUTDOWN -> {
                shutdownCleanly("Disconnected")
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AdbRemoteService.disconnect(this)
        shutdownCleanly("Disconnected")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (btReceiverRegistered) {
            try {
                unregisterReceiver(btSystemReceiver)
            } catch (_: Exception) {
            }
            btReceiverRegistered = false
        }
        shutdownCleanly("Disconnected")
        releaseWakeLockSafe()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * User-initiated Disconnect (red X / notification Disconnect):
     * Disconnects the host cleanly via disconnectSoft() while keeping the HID profile
     * registered & alive (NO unregisterApp / closeProfileProxy!). Removes the foreground
     * notification immediately so the app stays lightweight, and prevents Google TV's
     * 20-30ms post-disconnect drop cycle on the next reconnect.
     */
    private fun disconnectGracefully(reason: String) {
        deferredStopRunnable?.let { serviceHandler.removeCallbacks(it) }
        deferredStopRunnable = null
        cancelRepostNotif()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                controller?.disconnectSoft()
            } catch (_: Exception) {
            }
        }
        isConnected = false
        isConnecting = false
        isPairingMode = false
        pendingSuggestTvConnect = false
        pendingSuggestRepair = false
        currentDeviceName = null
        currentDeviceAddress = null
        isHidRegistered = controller?.isHidRegistered() == true
        lastStatusMessage = reason
        notifyUi(false, false, false, null, reason)
        if (inForeground) {
            try {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
                releaseWakeLockSafe()
            } catch (_: Exception) {
            }
            inForeground = false
        }
    }

    private fun shutdownCleanly(reason: String) {
        deferredStopRunnable?.let { serviceHandler.removeCallbacks(it) }
        deferredStopRunnable = null
        cancelRepostNotif()
        if (isShutDown) return
        isShutDown = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                controller?.disconnectAndRelease()
            } catch (_: Exception) {
            }
        }
        isConnected = false
        isConnecting = false
        isPairingMode = false
        pendingSuggestTvConnect = false
        pendingSuggestRepair = false
        currentDeviceName = null
        currentDeviceAddress = null
        isHidRegistered = controller?.isHidRegistered() == true
        lastStatusMessage = reason
        notifyUi(false, false, false, null, reason)
        if (inForeground) {
            try {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
                releaseWakeLockSafe()
            } catch (_: Exception) {
            }
            inForeground = false
        }
        releaseWakeLockSafe()
        stopSelf()
    }

    private fun notifyUi(
        connected: Boolean,
        connecting: Boolean,
        pairingMode: Boolean,
        deviceName: String?,
        message: String,
        suggestTvConnect: Boolean = false,
        suggestRepair: Boolean = false
    ) {
        try {
            val intent = Intent(BROADCAST_BT_STATUS).apply {
                setPackage(packageName)
                putExtra(EXTRA_CONNECTED, connected)
                putExtra(EXTRA_CONNECTING, connecting)
                putExtra(EXTRA_PAIRING_MODE, pairingMode)
                putExtra(EXTRA_DEVICE_NAME, deviceName)
                putExtra(EXTRA_MESSAGE, message)
                putExtra(EXTRA_SUGGEST_TV_CONNECT, suggestTvConnect)
                putExtra(EXTRA_SUGGEST_REPAIR, suggestRepair)
            }
            sendBroadcast(intent)
        } catch (_: Exception) {
        }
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
                    "Bluetooth TV Remote & Mouse",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Active Bluetooth Mouse, Remote & Keyboard for Android TV"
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

    private fun startForegroundSafe(statusText: String, forceNotify: Boolean = false) {
        cancelRepostNotif()
        lastNotifStatusText = statusText
        try {
            val openIntent = PendingIntent.getActivity(
                this,
                20,
                Intent(this, PhoneRemoteActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val disconnectIntent = PendingIntent.getService(
                this,
                21,
                Intent(this, BluetoothMouseService::class.java).apply { action = ACTION_DISCONNECT },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val repostIntent = PendingIntent.getService(
                this,
                22,
                Intent(this, BluetoothMouseService::class.java).apply { action = ACTION_REPOST_NOTIFICATION },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif_remote)
                .setContentTitle("Control BT-Wi-Fi • Bluetooth")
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
            inForeground = true
            acquireWakeLockSafe()
        } catch (e: Exception) {
            BtDebugLog.log("SVC", "BT startForeground err: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

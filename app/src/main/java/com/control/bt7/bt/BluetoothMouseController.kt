package com.control.bt7.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RequiresApi(Build.VERSION_CODES.P)
class BluetoothMouseController(
    private val context: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onStatusChanged(
            connected: Boolean,
            connecting: Boolean,
            pairingMode: Boolean,
            deviceName: String?,
            message: String,
            suggestTvConnect: Boolean = false,
            suggestRepair: Boolean = false
        )
    }

    companion object {
        const val REPORT_ID_MOUSE = 1
        const val REPORT_ID_KEYBOARD = 2
        const val REPORT_ID_CONSUMER = 3

        const val KEY_ENTER: Byte = 0x28
        const val KEY_ESC: Byte = 0x29
        const val KEY_BACKSPACE: Byte = 0x2A
        const val KEY_TAB: Byte = 0x2B
        const val KEY_SPACE: Byte = 0x2C
        const val KEY_RIGHT: Byte = 0x4F
        const val KEY_LEFT: Byte = 0x50
        const val KEY_DOWN: Byte = 0x51
        const val KEY_UP: Byte = 0x52
        const val KEY_I: Byte = 0x0C
        const val KEY_N: Byte = 0x11
        const val MOD_SHIFT: Byte = 0x02
        const val MOD_META: Byte = 0x08

        const val CONSUMER_POWER: Int = 0x0030
        const val CONSUMER_MENU: Int = 0x0040
        const val CONSUMER_APP_LAUNCHER: Int = 0x01A2
        const val CONSUMER_HOME: Int = 0x0223
        const val CONSUMER_BACK: Int = 0x0224
        const val CONSUMER_VOL_UP: Int = 0x00E9
        const val CONSUMER_VOL_DOWN: Int = 0x00EA
        const val CONSUMER_MUTE: Int = 0x00E2
        const val CONSUMER_PLAY_PAUSE: Int = 0x00CD
        const val CONSUMER_NEXT: Int = 0x00B5
        const val CONSUMER_PREV: Int = 0x00B6

        private const val MAX_CONNECT_ATTEMPTS = 3
        private const val CONNECT_TIMEOUT_MS = 6000L
        private const val BONDING_TIMEOUT_MS = 35000L
        private const val EARLY_DROP_WINDOW_MS = 8000L
        private const val RAPID_DROP_WINDOW_MS = 550L
        private const val REPAIR_TRIGGER_DROPS = 3
        private const val REPAIR_PROMPT_COOLDOWN_MS = 3L * 60L * 1000L
        private const val STABLE_CONNECTION_MS = 3500L
        private const val EARLY_RECONNECT_DELAY_MS = 1500L
        private const val POST_BOND_CONNECT_DELAY_MS = 3200L
        private const val ZOMBIE_FAIL_THRESHOLD = 5
        private const val MAX_HID_REGISTER_RETRIES = 6
        private const val BT_ON_SETTLE_DELAY_MS = 900L
        private const val KEY_HOLD_MS = 35L
        private const val CONSUMER_HOLD_MS = 35L
        private const val MOUSE_CLICK_HOLD_MS = 28L
        private const val TEXT_KEY_HOLD_MS = 24L
        private const val TEXT_KEY_GAP_MS = 18L
        private const val STUCK_TX_WATCHDOG_MS = 2500L
        private const val MOUSE_TX_LOG_INTERVAL_MS = 3000L

        private val COMPOSITE_HID_DESCRIPTOR: ByteArray = byteArrayOf(
            // ---------------- MOUSE (Report ID 1) ----------------
            0x05, 0x01,
            0x09, 0x02,
            0xA1.toByte(), 0x01,
            0x85.toByte(), REPORT_ID_MOUSE.toByte(),
            0x09, 0x01,
            0xA1.toByte(), 0x00,
            0x05, 0x09,
            0x19, 0x01,
            0x29, 0x03,
            0x15, 0x00,
            0x25, 0x01,
            0x95.toByte(), 0x03,
            0x75, 0x01,
            0x81.toByte(), 0x02,
            0x95.toByte(), 0x01,
            0x75, 0x05,
            0x81.toByte(), 0x03,
            0x05, 0x01,
            0x09, 0x30,
            0x09, 0x31,
            0x09, 0x38,
            0x15, 0x81.toByte(),
            0x25, 0x7F,
            0x75, 0x08,
            0x95.toByte(), 0x03,
            0x81.toByte(), 0x06,
            0xC0.toByte(),
            0xC0.toByte(),

            // ---------------- KEYBOARD (Report ID 2) ----------------
            0x05, 0x01,
            0x09, 0x06,
            0xA1.toByte(), 0x01,
            0x85.toByte(), REPORT_ID_KEYBOARD.toByte(),
            0x05, 0x07,
            0x19, 0xE0.toByte(),
            0x29, 0xE7.toByte(),
            0x15, 0x00,
            0x25, 0x01,
            0x75, 0x01,
            0x95.toByte(), 0x08,
            0x81.toByte(), 0x02,
            0x95.toByte(), 0x01,
            0x75, 0x08,
            0x81.toByte(), 0x01,
            0x95.toByte(), 0x06,
            0x75, 0x08,
            0x15, 0x00,
            0x25, 0x65,
            0x05, 0x07,
            0x19, 0x00,
            0x29, 0x65,
            0x81.toByte(), 0x00,
            0xC0.toByte(),

            // ---------------- CONSUMER CONTROL (Report ID 3) ----------------
            0x05, 0x0C,
            0x09, 0x01,
            0xA1.toByte(), 0x01,
            0x85.toByte(), REPORT_ID_CONSUMER.toByte(),
            0x15, 0x00,
            0x26, 0xFF.toByte(), 0x03,
            0x19, 0x00,
            0x2A, 0xFF.toByte(), 0x03,
            0x75, 0x10,
            0x95.toByte(), 0x01,
            0x81.toByte(), 0x00,
            0xC0.toByte()
        )

        fun charToHidKey(c: Char): Pair<Byte, Byte>? {
            return when (c) {
                in 'a'..'z' -> Pair(0x00, (0x04 + (c - 'a')).toByte())
                in 'A'..'Z' -> Pair(MOD_SHIFT, (0x04 + (c - 'A')).toByte())
                in '1'..'9' -> Pair(0x00, (0x1E + (c - '1')).toByte())
                '0' -> Pair(0x00, 0x27)
                ' ' -> Pair(0x00, KEY_SPACE)
                '\n' -> Pair(0x00, KEY_ENTER)
                '\t' -> Pair(0x00, KEY_TAB)
                '-' -> Pair(0x00, 0x2D)
                '_' -> Pair(MOD_SHIFT, 0x2D)
                '=' -> Pair(0x00, 0x2E)
                '+' -> Pair(MOD_SHIFT, 0x2E)
                '[' -> Pair(0x00, 0x2F)
                '{' -> Pair(MOD_SHIFT, 0x2F)
                ']' -> Pair(0x00, 0x30)
                '}' -> Pair(MOD_SHIFT, 0x30)
                '\\' -> Pair(0x00, 0x31)
                '|' -> Pair(MOD_SHIFT, 0x31)
                ';' -> Pair(0x00, 0x33)
                ':' -> Pair(MOD_SHIFT, 0x33)
                '\'' -> Pair(0x00, 0x34)
                '"' -> Pair(MOD_SHIFT, 0x34)
                ',' -> Pair(0x00, 0x36)
                '<' -> Pair(MOD_SHIFT, 0x36)
                '.' -> Pair(0x00, 0x37)
                '>' -> Pair(MOD_SHIFT, 0x37)
                '/' -> Pair(0x00, 0x38)
                '?' -> Pair(MOD_SHIFT, 0x38)
                '!' -> Pair(MOD_SHIFT, 0x1E)
                '@' -> Pair(MOD_SHIFT, 0x1F)
                '#' -> Pair(MOD_SHIFT, 0x20)
                '$' -> Pair(MOD_SHIFT, 0x21)
                '%' -> Pair(MOD_SHIFT, 0x22)
                '^' -> Pair(MOD_SHIFT, 0x23)
                '&' -> Pair(MOD_SHIFT, 0x24)
                '*' -> Pair(MOD_SHIFT, 0x25)
                '(' -> Pair(MOD_SHIFT, 0x26)
                ')' -> Pair(MOD_SHIFT, 0x27)
                else -> null
            }
        }
    }

    @Volatile
    private var sendExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val callbackExecutor = Executors.newSingleThreadExecutor()
    private val pendingTxCount = AtomicInteger(0)
    private val txInFlightStartMs = AtomicLong(0L)
    private val lastMouseTxLogMs = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val btAdapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    @Volatile
    private var hidDevice: BluetoothHidDevice? = null

    @Volatile
    private var connectedHost: BluetoothDevice? = null

    @Volatile
    private var desiredTarget: BluetoothDevice? = null

    @Volatile
    private var lastAttemptedAddress: String? = null

    @Volatile
    private var bondingDeviceAddress: String? = null

    @Volatile
    private var connectAttemptCount: Int = 0

    @Volatile
    private var manualDisconnectInProgress: Boolean = false

    @Volatile
    private var pairingModeActive: Boolean = false

    @Volatile
    private var refreshingSdpForRetry: Boolean = false

    @Volatile
    private var lastConnectFailed: Boolean = false

    @Volatile
    private var connectedAtMs: Long = 0L

    @Volatile
    private var awaitingTvIncoming: Boolean = false

    @Volatile
    private var pendingPairingWhenBtOn: Boolean = false

    @Volatile
    private var earlyDropReconnectUsed: Boolean = false

    @Volatile
    private var lastConnectionWasFromTvWait: Boolean = false

    @Volatile
    private var consecutiveRapidDrops: Int = 0

    @Volatile
    private var rapidDropAddress: String? = null

    @Volatile
    private var lastRepairPromptAtMs: Long = 0L

    @Volatile
    private var lastEnterPairingAtMs: Long = 0L

    @Volatile
    private var zombieReconnectUsed: Boolean = false

    private val consecutiveSendFailures = AtomicInteger(0)
    private val zombieRecoveryInFlight = AtomicBoolean(false)

    @Volatile
    private var anyBondingAddress: String? = null

    @Volatile
    private var hidRegisterRetryCount: Int = 0

    private var earlyReconnectRunnable: Runnable? = null
    private var postBondConnectRunnable: Runnable? = null
    private var stableResetRunnable: Runnable? = null
    private var hidRegisterRetryRunnable: Runnable? = null
    private var anyBondingClearRunnable: Runnable? = null

    private fun cancelPostBondConnect() {
        postBondConnectRunnable?.let { mainHandler.removeCallbacks(it) }
        postBondConnectRunnable = null
    }

    private fun cancelStableReset() {
        stableResetRunnable?.let { mainHandler.removeCallbacks(it) }
        stableResetRunnable = null
    }

    private fun cancelHidRegisterRetry() {
        hidRegisterRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        hidRegisterRetryRunnable = null
    }

    private fun clearAnyBondingLock() {
        anyBondingClearRunnable?.let { mainHandler.removeCallbacks(it) }
        anyBondingClearRunnable = null
        anyBondingAddress = null
    }

    private fun isAnyBondingActive(): Boolean {
        return bondingDeviceAddress != null || anyBondingAddress != null
    }

    private fun resetRapidDropTracker() {
        consecutiveRapidDrops = 0
        rapidDropAddress = null
    }

    fun isHidRegistered(): Boolean = isRegistered.get()

    private val isRegistered = AtomicBoolean(false)
    private val isProxyRequested = AtomicBoolean(false)
    private val proxyGeneration = AtomicInteger(0)

    private val retryRunnable = Runnable {
        val target = desiredTarget ?: return@Runnable
        if (manualDisconnectInProgress || bondingDeviceAddress != null) return@Runnable
        if (connectedHost?.address == target.address) return@Runnable
        if (!isDeviceBondedOrBonding(target)) {
            BtDebugLog.log("BT", "retryRunnable cancelled: ${safeName(target)} is no longer paired")
            desiredTarget = null
            connectAttemptCount = 0
            listener.onStatusChanged(false, false, pairingModeActive, null, "Device unpaired • Tap Bluetooth icon")
            return@Runnable
        }
        if (hidDevice != null && isRegistered.get()) {
            attemptConnectNow(target)
        } else {
            prepareAndRegister(forceRefresh = false)
        }
    }

    private val connectTimeoutRunnable = Runnable {
        val target = desiredTarget ?: return@Runnable
        if (manualDisconnectInProgress) return@Runnable
        if (connectedHost?.address == target.address) return@Runnable

        // Never time out while the user is actively accepting a Pair prompt on Phone & TV!
        if (bondingDeviceAddress != null || isDeviceCurrentlyBonding(target)) {
            onDeviceBonding(target)
            return@Runnable
        }

        val name = safeName(target)
        BtDebugLog.log("BT", "Connect timeout (attempt=$connectAttemptCount/$MAX_CONNECT_ATTEMPTS, reg=${isRegistered.get()}) target=$name")
        try {
            hidDevice?.disconnect(target)
        } catch (_: Exception) {
        }

        if (!isDeviceBondedOrBonding(target)) {
            BtDebugLog.log("BT", "Connect timeout cancelled: $name is unpaired")
            desiredTarget = null
            connectAttemptCount = 0
            listener.onStatusChanged(false, false, pairingModeActive, null, "Device unpaired • Tap Bluetooth icon")
            return@Runnable
        }

        if (connectAttemptCount < MAX_CONNECT_ATTEMPTS) {
            if (hidDevice != null && isRegistered.get() && !isAnyBondingActive()) {
                listener.onStatusChanged(
                    false,
                    true,
                    false,
                    name,
                    "Refreshing HID (${connectAttemptCount + 1}/$MAX_CONNECT_ATTEMPTS)..."
                )
                refreshingSdpForRetry = true
                try {
                    hidDevice?.unregisterApp()
                } catch (_: Exception) {
                    refreshingSdpForRetry = false
                    mainHandler.removeCallbacks(retryRunnable)
                    mainHandler.postDelayed(retryRunnable, 900L)
                }
            } else if (hidDevice != null && isRegistered.get()) {
                // Another device is bonding — retry calmly without tearing down HID SDP!
                mainHandler.removeCallbacks(retryRunnable)
                mainHandler.postDelayed(retryRunnable, 1100L)
            } else {
                // Proxy/registration itself stalled -> cleanly reopen HID proxy and retry!
                connectAttemptCount++
                listener.onStatusChanged(
                    false,
                    true,
                    false,
                    name,
                    "Retrying ($connectAttemptCount/$MAX_CONNECT_ATTEMPTS)..."
                )
                resetProxySilently()
                mainHandler.postDelayed({
                    if (!manualDisconnectInProgress && desiredTarget != null) {
                        prepareAndRegister(forceRefresh = false)
                    }
                }, 450L)
            }
        } else {
            triggerTvConnectFallback()
        }
    }

    private val bondingTimeoutRunnable = Runnable {
        if (bondingDeviceAddress == null) return@Runnable
        bondingDeviceAddress = null
        desiredTarget = null
        connectAttemptCount = 0
        lastConnectFailed = true
        listener.onStatusChanged(false, false, pairingModeActive, null, "Pairing timed out • Tap ↻")
    }

    /**
     * Triggered ONLY after all 3 connect attempts fail (or immediate <3.5s drop).
     * Emits suggestTvConnect=true (opens OK-only popup & keeps Foreground Service awake)
     * AND silently resets/re-registers a 100% fresh HID SDP profile so TV-side Connect succeeds!
     */
    @SuppressLint("MissingPermission")
    private fun triggerTvConnectFallback() {
        desiredTarget = null
        connectAttemptCount = 0
        lastConnectFailed = true
        awaitingTvIncoming = true
        earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        earlyReconnectRunnable = null
        cancelPostBondConnect()
        earlyDropReconnectUsed = false
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(connectTimeoutRunnable)

        BtDebugLog.log("BT", "Fallback -> Connect from TV (hid=${hidDevice != null}, reg=${isRegistered.get()})")
        listener.onStatusChanged(
            false,
            false,
            false,
            null,
            "Tap ↻ or connect from TV",
            suggestTvConnect = true
        )

        // Keep HID steadily registered for incoming TV connect (avoid tearing down SDP mid-attempt!)
        val existing = hidDevice
        if (existing != null) {
            if (!isRegistered.get()) {
                registerHidApp(existing)
            } else {
                BtDebugLog.log("BT", "HID already registered & listening calmly for incoming TV connect")
            }
        } else {
            prepareAndRegister(forceRefresh = false)
        }

        // Safety check: guarantee HID is registered & listening after 1.2s
        mainHandler.postDelayed({
            if (awaitingTvIncoming && !manualDisconnectInProgress && connectedHost == null && desiredTarget == null) {
                if (hidDevice == null || !isRegistered.get()) {
                    BtDebugLog.log("BT", "Safety check: re-ensuring HID registration for TV connect")
                    prepareAndRegister(forceRefresh = false)
                }
            }
        }, 1200L)
    }

    @SuppressLint("MissingPermission")
    private fun triggerRepairSuggestion(device: BluetoothDevice?, customMessage: String? = null) {
        desiredTarget = null
        connectAttemptCount = 0
        lastConnectFailed = true
        awaitingTvIncoming = false
        lastConnectionWasFromTvWait = false
        earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        earlyReconnectRunnable = null
        cancelPostBondConnect()
        cancelStableReset()
        earlyDropReconnectUsed = false
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(connectTimeoutRunnable)

        val name = safeName(device)
        val now = SystemClock.uptimeMillis()
        val inCooldown = lastRepairPromptAtMs > 0L && (now - lastRepairPromptAtMs) < REPAIR_PROMPT_COOLDOWN_MS
        resetRapidDropTracker()
        if (inCooldown) {
            BtDebugLog.log("BT", "Re-Pair prompt suppressed (cooldown active) -> calm status for $name")
            listener.onStatusChanged(
                false,
                false,
                false,
                name,
                "Disconnected • Tap ↻ to reconnect",
                suggestTvConnect = false,
                suggestRepair = false
            )
            return
        }

        lastRepairPromptAtMs = now
        val msg = customMessage ?: "Pairing cache glitch • Re-pair TV"
        BtDebugLog.log("BT", "Smart Re-Pair triggered for $name")
        listener.onStatusChanged(
            false,
            false,
            false,
            name,
            msg,
            suggestTvConnect = false,
            suggestRepair = true
        )
    }

    fun clearTvConnectWait() {
        if (awaitingTvIncoming) {
            BtDebugLog.log("BT", "Cleared TV connect wait (user dismissed popup)")
        }
        awaitingTvIncoming = false
        lastConnectionWasFromTvWait = false
    }

    fun clearRepairPrompt() {
        BtDebugLog.log("BT", "Cleared Pairing Issue prompt (3m cooldown armed)")
        lastRepairPromptAtMs = SystemClock.uptimeMillis()
        resetRapidDropTracker()
        lastConnectionWasFromTvWait = false
    }

    @SuppressLint("MissingPermission")
    fun clearPairingMode() {
        val wasPairing = pairingModeActive || pendingPairingWhenBtOn
        pairingModeActive = false
        pendingPairingWhenBtOn = false
        if (wasPairing) {
            BtDebugLog.log("BT", "Cleared pairing mode (user closed Pair New TV)")
        }
        // If actively bonding or connecting, don't override status
        if (bondingDeviceAddress != null || desiredTarget != null) return

        val activeHost = connectedHost ?: findAlreadyConnectedHost()
        if (activeHost != null) {
            connectedHost = activeHost
            lastAttemptedAddress = activeHost.address
            lastConnectFailed = false
            listener.onStatusChanged(true, false, false, safeName(activeHost), "Connected • Mouse & Remote")
        } else {
            listener.onStatusChanged(false, false, false, null, "Tap Bluetooth icon to connect")
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        @SuppressLint("MissingPermission")
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            isRegistered.set(registered)
            BtDebugLog.log("BT", "HID onAppStatusChanged: registered=$registered plugged=${pluggedDevice?.name ?: "none"} waitTv=$awaitingTvIncoming pair=$pairingModeActive")
            if (registered) {
                cancelHidRegisterRetry()
                hidRegisterRetryCount = 0
                refreshingSdpForRetry = false
                val existingHost = findAlreadyConnectedHost()
                if (existingHost != null && desiredTarget == null) {
                    mainHandler.removeCallbacks(connectTimeoutRunnable)
                    mainHandler.removeCallbacks(retryRunnable)
                    connectedHost = existingHost
                    connectedAtMs = SystemClock.uptimeMillis()
                    lastAttemptedAddress = existingHost.address
                    pairingModeActive = false
                    awaitingTvIncoming = false
                    lastConnectFailed = false
                    listener.onStatusChanged(true, false, false, safeName(existingHost), "Connected • Mouse & Remote")
                    return
                }

                // IMPORTANT: Use ONLY desiredTarget (never stale pluggedDevice!) so Pairing & WaitTv states never get skipped!
                val target = desiredTarget
                if (target != null && !manualDisconnectInProgress && bondingDeviceAddress == null) {
                    mainHandler.removeCallbacks(retryRunnable)
                    mainHandler.postDelayed(retryRunnable, 500L)
                } else if (earlyReconnectRunnable != null) {
                    // Waiting for post-SDP-refresh early reconnect timer — keep "Reconnecting..." intact!
                } else if (pairingModeActive) {
                    listener.onStatusChanged(
                        false,
                        false,
                        true,
                        "Pairing Ready",
                        "Pair phone from TV Bluetooth Settings"
                    )
                } else if (awaitingTvIncoming) {
                    // Fresh HID profile is now registered & listening; keep Foreground + TV Connect popup intact!
                    listener.onStatusChanged(
                        false,
                        false,
                        false,
                        null,
                        "Tap ↻ or connect from TV",
                        suggestTvConnect = true
                    )
                } else if (bondingDeviceAddress == null) {
                    listener.onStatusChanged(false, false, false, null, "Ready • Tap Bluetooth icon")
                }
            } else {
                connectedHost = null
                if (refreshingSdpForRetry) {
                    val hid = hidDevice
                    if (hid != null && !manualDisconnectInProgress) {
                        mainHandler.postDelayed({ registerHidApp(hid) }, 350L)
                    }
                    return
                }
                if (awaitingTvIncoming && !manualDisconnectInProgress) {
                    // Mid silent reset for TV-side Connect — keep popup & foreground intact!
                    return
                }
                if (!manualDisconnectInProgress && (desiredTarget != null || pairingModeActive || earlyReconnectRunnable != null)) {
                    mainHandler.postDelayed({ prepareAndRegister(forceRefresh = false) }, 700L)
                } else {
                    // Do NOT spam background re-register while idle (prevents Android 16 ok=false loops).
                    // HID will cleanly re-register when user returns to app or taps Connect / Pair.
                    BtDebugLog.log("BT", "Idle HID released by system -> waiting for next open/connect")
                    listener.onStatusChanged(false, false, false, null, "Tap Bluetooth icon to connect")
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            val name = safeName(device)
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    val cameFromTvWait = awaitingTvIncoming
                    BtDebugLog.log("BT", "STATE_CONNECTED <- $name (${device?.address}) [fromTvWait=$cameFromTvWait]")
                    earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
                    earlyReconnectRunnable = null
                    cancelPostBondConnect()
                    cancelStableReset()
                    mainHandler.removeCallbacks(retryRunnable)
                    mainHandler.removeCallbacks(connectTimeoutRunnable)
                    mainHandler.removeCallbacks(bondingTimeoutRunnable)
                    manualDisconnectInProgress = false
                    pairingModeActive = false
                    pendingPairingWhenBtOn = false
                    lastConnectionWasFromTvWait = cameFromTvWait
                    awaitingTvIncoming = false
                    refreshingSdpForRetry = false
                    lastConnectFailed = false
                    bondingDeviceAddress = null
                    connectAttemptCount = 0
                    desiredTarget = null
                    consecutiveSendFailures.set(0)
                    zombieRecoveryInFlight.set(false)
                    connectedHost = device
                    connectedAtMs = SystemClock.uptimeMillis()
                    lastAttemptedAddress = device?.address
                    listener.onStatusChanged(true, false, false, name, "Connected • Mouse & Remote")

                    // Once link stays alive for 3.5s, clear rapid-drop & zombie recovery counters cleanly
                    val addr = device?.address
                    val stableTask = Runnable {
                        stableResetRunnable = null
                        if (connectedHost?.address == addr) {
                            resetRapidDropTracker()
                            lastRepairPromptAtMs = 0L
                            lastConnectionWasFromTvWait = false
                            earlyDropReconnectUsed = false
                            zombieReconnectUsed = false
                        }
                    }
                    stableResetRunnable = stableTask
                    mainHandler.postDelayed(stableTask, STABLE_CONNECTION_MS)
                }

                BluetoothProfile.STATE_CONNECTING -> {
                    BtDebugLog.log("BT", "STATE_CONNECTING -> $name (attempt=$connectAttemptCount)")
                    if (bondingDeviceAddress == null) {
                        val label = if (connectAttemptCount > 1) {
                            "Retrying ($connectAttemptCount/$MAX_CONNECT_ATTEMPTS)..."
                        } else {
                            "Connecting..."
                        }
                        listener.onStatusChanged(false, true, pairingModeActive, name, label)
                        armConnectTimeout()
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    mainHandler.removeCallbacks(connectTimeoutRunnable)
                    cancelStableReset()
                    val wasConnected = (connectedHost?.address == device?.address)
                    val heldMs = if (wasConnected && connectedAtMs > 0L) (SystemClock.uptimeMillis() - connectedAtMs) else -1L
                    BtDebugLog.log("BT", "STATE_DISCONNECTED <- $name (wasConn=$wasConnected held=${heldMs}ms attempt=$connectAttemptCount manual=$manualDisconnectInProgress)")
                    if (wasConnected) {
                        connectedHost = null
                        consecutiveSendFailures.set(0)
                    }

                    // Ignore duplicate Android 15/16 STATE_DISCONNECTED bursts while an SDP refresh or early reconnect is already active!
                    if (!manualDisconnectInProgress && !wasConnected &&
                        (refreshingSdpForRetry || earlyReconnectRunnable != null)
                    ) {
                        BtDebugLog.log("BT", "Duplicate STATE_DISCONNECTED ignored (refreshing=$refreshingSdpForRetry earlyRec=${earlyReconnectRunnable != null})")
                        return
                    }

                    // If pairing dialog is currently open on Phone & TV, pause retries and wait for BOND_BONDED!
                    if (!manualDisconnectInProgress && device != null &&
                        (bondingDeviceAddress == device.address || isDeviceCurrentlyBonding(device))
                    ) {
                        onDeviceBonding(device)
                        return
                    }

                    val target = desiredTarget
                    if (!manualDisconnectInProgress && target != null &&
                        device?.address == target.address && !isDeviceBondedOrBonding(target)
                    ) {
                        BtDebugLog.log("BT", "Stopping retries: $name is no longer paired (bond=NONE)")
                        desiredTarget = null
                        connectAttemptCount = 0
                        listener.onStatusChanged(false, false, pairingModeActive, null, "Device unpaired • Tap Bluetooth icon")
                        return
                    }
                    if (!manualDisconnectInProgress && target != null &&
                        device?.address == target.address && connectAttemptCount < MAX_CONNECT_ATTEMPTS
                    ) {
                        if (connectAttemptCount == 1 && hidDevice != null && !isAnyBondingActive()) {
                            listener.onStatusChanged(
                                false,
                                true,
                                false,
                                name,
                                "Refreshing HID (2/$MAX_CONNECT_ATTEMPTS)..."
                            )
                            refreshingSdpForRetry = true
                            try {
                                hidDevice?.unregisterApp()
                            } catch (_: Exception) {
                                refreshingSdpForRetry = false
                                mainHandler.removeCallbacks(retryRunnable)
                                mainHandler.postDelayed(retryRunnable, 950L)
                            }
                        } else {
                            val backoffMs = 1000L + (connectAttemptCount * 400L)
                            listener.onStatusChanged(
                                false,
                                true,
                                false,
                                name,
                                "Retrying (${connectAttemptCount + 1}/$MAX_CONNECT_ATTEMPTS)..."
                            )
                            mainHandler.removeCallbacks(retryRunnable)
                            mainHandler.postDelayed(retryRunnable, backoffMs)
                        }
                    } else {
                        desiredTarget = null
                        connectAttemptCount = 0
                        if (pairingModeActive && !manualDisconnectInProgress) {
                            listener.onStatusChanged(
                                false,
                                false,
                                true,
                                "Pairing Ready",
                                "Pair phone from TV Bluetooth Settings"
                            )
                        } else {
                            val droppedEarly = wasConnected &&
                                !manualDisconnectInProgress &&
                                connectedAtMs > 0L &&
                                heldMs in 0 until EARLY_DROP_WINDOW_MS
                            val isRapidDrop = wasConnected &&
                                !manualDisconnectInProgress &&
                                heldMs in 0 until RAPID_DROP_WINDOW_MS

                            if (isRapidDrop && device != null) {
                                if (rapidDropAddress == device.address) {
                                    consecutiveRapidDrops++
                                } else {
                                    rapidDropAddress = device.address
                                    consecutiveRapidDrops = 1
                                }
                                BtDebugLog.log("BT", "Rapid drop #$consecutiveRapidDrops/$REPAIR_TRIGGER_DROPS (held=${heldMs}ms, fromTvWait=$lastConnectionWasFromTvWait)")
                            } else if (wasConnected && !droppedEarly) {
                                resetRapidDropTracker()
                                lastConnectionWasFromTvWait = false
                            }

                            if (manualDisconnectInProgress) {
                                lastConnectFailed = false
                                awaitingTvIncoming = false
                                lastConnectionWasFromTvWait = false
                                earlyDropReconnectUsed = false
                                listener.onStatusChanged(false, false, false, null, "Disconnected")
                            } else if (isRapidDrop && consecutiveRapidDrops >= REPAIR_TRIGGER_DROPS && device != null) {
                                // 3 rapid <1s drops in a row -> definite TV/Phone Bluetooth Pairing Cache glitch!
                                triggerRepairSuggestion(device)
                            } else if (droppedEarly && lastConnectionWasFromTvWait) {
                                // TV-initiated connect dropped quickly — stay calmly in TV-wait mode (ZERO phone-side collision!)
                                BtDebugLog.log("BT", "TV-side connect dropped quickly -> keeping HID calmly ready without phone reconnect")
                                awaitingTvIncoming = true
                                lastConnectionWasFromTvWait = false
                                earlyDropReconnectUsed = false
                                listener.onStatusChanged(
                                    false,
                                    false,
                                    false,
                                    null,
                                    "Tap ↻ or connect from TV",
                                    suggestTvConnect = true
                                )
                            } else if (droppedEarly && !earlyDropReconnectUsed && device != null) {
                                // Phone-initiated early drop -> single calm reconnect without thrashing unregisterApp()!
                                earlyDropReconnectUsed = true
                                desiredTarget = null
                                connectAttemptCount = 0
                                pairingModeActive = false
                                awaitingTvIncoming = false
                                mainHandler.removeCallbacks(retryRunnable)
                                mainHandler.removeCallbacks(connectTimeoutRunnable)
                                earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
                                cancelPostBondConnect()
                                BtDebugLog.log("BT", "Early drop (held=${heldMs}ms) -> calm reconnect to $name in ${EARLY_RECONNECT_DELAY_MS}ms")
                                listener.onStatusChanged(false, true, false, name, "Reconnecting...")

                                val reconnectTask = Runnable {
                                    earlyReconnectRunnable = null
                                    if (!manualDisconnectInProgress &&
                                        connectedHost?.address != device.address &&
                                        isDeviceBondedOrBonding(device)
                                    ) {
                                        connectToAddressInternal(
                                            device.address,
                                            allowAutoReset = false,
                                            isEarlyReconnect = true
                                        )
                                    } else {
                                        BtDebugLog.log("BT", "Early reconnect skipped (unpaired or disconnected)")
                                    }
                                }
                                earlyReconnectRunnable = reconnectTask
                                mainHandler.postDelayed(reconnectTask, EARLY_RECONNECT_DELAY_MS)

                                if (hidDevice == null || !isRegistered.get()) {
                                    prepareAndRegister(forceRefresh = false)
                                }
                            } else if (wasConnected && !droppedEarly) {
                                lastConnectFailed = false
                                awaitingTvIncoming = false
                                lastConnectionWasFromTvWait = false
                                earlyDropReconnectUsed = false
                                listener.onStatusChanged(false, false, false, null, "Disconnected from $name")
                            } else {
                                triggerTvConnectFallback()
                            }
                        }
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            val dev = device ?: return
            BtDebugLog.log("BT", "onGetReport <- ${safeName(dev)} type=$type id=$id buf=$bufferSize")
            val empty = when (id.toInt()) {
                REPORT_ID_MOUSE -> ByteArray(4)
                REPORT_ID_KEYBOARD -> ByteArray(8)
                REPORT_ID_CONSUMER -> ByteArray(2)
                else -> ByteArray(1)
            }
            val payload = if (bufferSize in 1 until empty.size) ByteArray(bufferSize) else empty
            try {
                hidDevice?.replyReport(dev, type, id, payload)
            } catch (e: Exception) {
                BtDebugLog.log("BT", "replyReport error: ${e.message}")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            val dev = device ?: return
            BtDebugLog.log("BT", "onSetReport <- ${safeName(dev)} type=$type id=$id len=${data?.size ?: 0}")
            try {
                hidDevice?.reportError(dev, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            } catch (e: Exception) {
                BtDebugLog.log("BT", "reportError failed: ${e.message}")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            BtDebugLog.log("BT", "onSetProtocol <- ${safeName(device)} protocol=$protocol")
        }

        @SuppressLint("MissingPermission")
        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {
            BtDebugLog.log("BT", "onInterruptData <- ${safeName(device)} id=$reportId len=${data?.size ?: 0}")
        }

        @SuppressLint("MissingPermission")
        override fun onVirtualCableUnplug(device: BluetoothDevice?) {
            BtDebugLog.log("BT", "onVirtualCableUnplug <- ${safeName(device)}")
            if (connectedHost?.address == device?.address) {
                mainHandler.removeCallbacks(connectTimeoutRunnable)
                connectedHost = null
                desiredTarget = null
                listener.onStatusChanged(false, false, false, null, "TV disconnected Bluetooth")
            }
        }
    }

    private fun createProfileListener(gen: Int): BluetoothProfile.ServiceListener {
        return object : BluetoothProfile.ServiceListener {
            @SuppressLint("MissingPermission")
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                val hid = proxy as? BluetoothHidDevice ?: return
                if (gen != proxyGeneration.get()) {
                    BtDebugLog.log("BT", "onServiceConnected STALE_IGNORED (gen=$gen curr=${proxyGeneration.get()})")
                    try {
                        btAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
                    } catch (_: Exception) {
                    }
                    return
                }
                BtDebugLog.log("BT", "HID proxy connected (gen=$gen)")
                hidDevice = hid
                registerHidApp(hid)
            }

            @SuppressLint("MissingPermission")
            override fun onServiceDisconnected(profile: Int) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                if (gen != proxyGeneration.get()) {
                    BtDebugLog.log("BT", "onServiceDisconnected STALE_IGNORED (gen=$gen curr=${proxyGeneration.get()})")
                    return
                }
                BtDebugLog.log("BT", "HID proxy disconnected (active gen=$gen waitTv=$awaitingTvIncoming pair=$pairingModeActive)")
                mainHandler.removeCallbacks(retryRunnable)
                mainHandler.removeCallbacks(connectTimeoutRunnable)
                hidDevice = null
                connectedHost = null
                isRegistered.set(false)
                isProxyRequested.set(false)

                if (!manualDisconnectInProgress && (awaitingTvIncoming || pairingModeActive || desiredTarget != null)) {
                    BtDebugLog.log("BT", "Auto-recovering HID proxy in 500ms...")
                    mainHandler.postDelayed({
                        if (!manualDisconnectInProgress && hidDevice == null &&
                            (awaitingTvIncoming || pairingModeActive || desiredTarget != null)
                        ) {
                            prepareAndRegister(forceRefresh = false)
                        }
                    }, 500L)
                } else {
                    listener.onStatusChanged(false, false, false, null, "Bluetooth reset")
                }
            }
        }
    }

    private fun armConnectTimeout() {
        mainHandler.removeCallbacks(connectTimeoutRunnable)
        mainHandler.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS)
    }

    @SuppressLint("MissingPermission")
    private fun isDeviceCurrentlyBonding(device: BluetoothDevice?): Boolean {
        return try {
            device?.bondState == BluetoothDevice.BOND_BONDING
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun isDeviceBondedOrBonding(device: BluetoothDevice?): Boolean {
        return try {
            val st = device?.bondState
            st == BluetoothDevice.BOND_BONDED || st == BluetoothDevice.BOND_BONDING
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun resetProxySilently() {
        val newGen = proxyGeneration.incrementAndGet()
        BtDebugLog.log("BT", "resetProxySilently (bump gen->$newGen)")
        val oldHid = hidDevice
        if (oldHid != null) {
            try {
                if (isRegistered.getAndSet(false)) {
                    oldHid.unregisterApp()
                }
            } catch (_: Exception) {
            }
            try {
                btAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, oldHid)
            } catch (_: Exception) {
            }
        }
        hidDevice = null
        isProxyRequested.set(false)
    }

    @SuppressLint("MissingPermission")
    private fun safeName(device: BluetoothDevice?): String {
        return try {
            device?.name ?: device?.address ?: "TV"
        } catch (_: Exception) {
            "TV"
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeCancelDiscovery() {
        try {
            if (btAdapter?.isDiscovering == true) {
                btAdapter.cancelDiscovery()
            }
        } catch (_: SecurityException) {
            // Android 12+ requires BLUETOOTH_SCAN for cancelDiscovery; safely ignore!
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun findAlreadyConnectedHost(): BluetoothDevice? {
        return try {
            hidDevice?.getDevicesMatchingConnectionStates(intArrayOf(BluetoothProfile.STATE_CONNECTED))
                ?.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun onBluetoothAdapterStateChanged(enabled: Boolean) {
        if (!enabled) {
            val wasPairing = pairingModeActive || pendingPairingWhenBtOn
            mainHandler.removeCallbacksAndMessages(null)
            earlyReconnectRunnable = null
            postBondConnectRunnable = null
            stableResetRunnable = null
            hidRegisterRetryRunnable = null
            anyBondingClearRunnable = null
            hidRegisterRetryCount = 0
            connectedHost = null
            desiredTarget = null
            bondingDeviceAddress = null
            anyBondingAddress = null
            awaitingTvIncoming = false
            lastConnectionWasFromTvWait = false
            pendingPairingWhenBtOn = wasPairing
            if (!wasPairing) {
                pairingModeActive = false
            }
            refreshingSdpForRetry = false
            lastConnectFailed = false
            resetRapidDropTracker()
            proxyGeneration.incrementAndGet()
            isRegistered.set(false)
            isProxyRequested.set(false)
            hidDevice = null
            BtDebugLog.log("BT", "Adapter turned OFF -> cleared HID state (resumePair=$wasPairing)")
            listener.onStatusChanged(false, false, false, null, "Turn ON Bluetooth first")
        } else {
            BtDebugLog.log("BT", "Adapter turned ON -> scheduling HID init in ${BT_ON_SETTLE_DELAY_MS}ms (resumePair=$pendingPairingWhenBtOn)")
            mainHandler.postDelayed({
                if (pendingPairingWhenBtOn) {
                    pendingPairingWhenBtOn = false
                    enterPairingMode()
                } else {
                    prepareAndRegister(forceRefresh = false)
                }
            }, BT_ON_SETTLE_DELAY_MS)
        }
    }

    @SuppressLint("MissingPermission")
    fun onDeviceBonding(device: BluetoothDevice) {
        // Always lock HID against unregisterApp() while ANY device is actively bonding (even from Settings!)
        anyBondingAddress = device.address
        anyBondingClearRunnable?.let { mainHandler.removeCallbacks(it) }
        val clearTask = Runnable {
            anyBondingClearRunnable = null
            if (anyBondingAddress == device.address) {
                anyBondingAddress = null
            }
        }
        anyBondingClearRunnable = clearTask
        mainHandler.postDelayed(clearTask, BONDING_TIMEOUT_MS)

        if (manualDisconnectInProgress) return
        // Accept bonding when user tapped "Pair New TV" OR actively tapped connect/↻ inside the app!
        val relevant = pairingModeActive ||
            desiredTarget?.address == device.address ||
            bondingDeviceAddress == device.address
        if (!relevant) {
            BtDebugLog.log("BT", "External bonding detected -> ${safeName(device)} (protecting HID SDP)")
            // Make sure HID is registered so TV discovers our HID service during pairing!
            if (hidDevice == null || !isRegistered.get()) {
                prepareAndRegister(forceRefresh = false)
            }
            return
        }

        BtDebugLog.log("BT", "onDeviceBonding -> ${safeName(device)} (pairMode=$pairingModeActive)")
        awaitingTvIncoming = false
        bondingDeviceAddress = device.address
        desiredTarget = device
        lastAttemptedAddress = device.address
        connectAttemptCount = 0
        cancelPostBondConnect()
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(connectTimeoutRunnable)
        mainHandler.removeCallbacks(bondingTimeoutRunnable)
        mainHandler.postDelayed(bondingTimeoutRunnable, BONDING_TIMEOUT_MS)

        listener.onStatusChanged(
            false,
            true,
            pairingModeActive,
            safeName(device),
            "Pairing... Accept on Phone & TV"
        )
    }

    /**
     * Auto-connects cleanly after pairing completes — whether initiated via "Pair New TV"
     * OR via the top-bar ↻ button! Does NOT auto-connect if user paired manually in Phone Settings.
     */
    @SuppressLint("MissingPermission")
    fun onDeviceBonded(device: BluetoothDevice): Boolean {
        if (anyBondingAddress == device.address) {
            clearAnyBondingLock()
        }
        if (manualDisconnectInProgress) return false
        val relevant = pairingModeActive ||
            desiredTarget?.address == device.address ||
            bondingDeviceAddress == device.address
        if (!relevant) return false

        BtDebugLog.log("BT", "onDeviceBonded -> ${safeName(device)} (alreadyConn=${connectedHost?.address == device.address})")
        bondingDeviceAddress = null
        pairingModeActive = false
        awaitingTvIncoming = false
        lastConnectFailed = false
        earlyDropReconnectUsed = false
        zombieReconnectUsed = false
        lastConnectionWasFromTvWait = false
        resetRapidDropTracker()
        desiredTarget = device
        lastAttemptedAddress = device.address
        earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        earlyReconnectRunnable = null
        cancelPostBondConnect()
        mainHandler.removeCallbacks(bondingTimeoutRunnable)
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(connectTimeoutRunnable)

        // If TV already connected via HID during bonding, stay connected!
        if (connectedHost?.address == device.address) {
            desiredTarget = null
            listener.onStatusChanged(true, false, false, safeName(device), "Connected • Mouse & Remote")
            return true
        }

        listener.onStatusChanged(false, true, false, safeName(device), "Paired! Connecting...")

        // Wait 3200ms so Google TV finishes saving the link key & SDP query (cancelled if TV connects or falls back first!)
        BtDebugLog.log("BT", "Post-bond wait ${POST_BOND_CONNECT_DELAY_MS}ms before phone-side HID connect")
        val task = Runnable {
            postBondConnectRunnable = null
            if (!manualDisconnectInProgress && !awaitingTvIncoming && connectedHost?.address != device.address) {
                safeCancelDiscovery()
                connectToAddressInternal(device.address, allowAutoReset = false, isEarlyReconnect = false)
            }
        }
        postBondConnectRunnable = task
        mainHandler.postDelayed(task, POST_BOND_CONNECT_DELAY_MS)
        return true
    }

    @SuppressLint("MissingPermission")
    fun onDeviceUnbonded(device: BluetoothDevice) {
        val addr = device.address
        val name = safeName(device)
        if (anyBondingAddress == addr) {
            clearAnyBondingLock()
        }
        if (rapidDropAddress == addr) {
            resetRapidDropTracker()
        }

        var affected = false
        if (connectedHost?.address == addr) {
            affected = true
            cancelStableReset()
            connectedHost = null
            consecutiveSendFailures.set(0)
            zombieRecoveryInFlight.set(false)
            BtDebugLog.log("BT", "Connected device $name was unpaired -> cleared active session")
        }
        if (desiredTarget?.address == addr || lastAttemptedAddress == addr) {
            affected = true
            earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
            earlyReconnectRunnable = null
            cancelPostBondConnect()
            mainHandler.removeCallbacks(retryRunnable)
            mainHandler.removeCallbacks(connectTimeoutRunnable)
            desiredTarget = null
            connectAttemptCount = 0
            lastConnectFailed = false
            awaitingTvIncoming = false
            lastConnectionWasFromTvWait = false
            if (lastAttemptedAddress == addr) {
                lastAttemptedAddress = null
            }
            BtDebugLog.log("BT", "Cleared pending reconnect/target for unpaired device $name")
        }
        if (bondingDeviceAddress == addr) {
            affected = true
            bondingDeviceAddress = null
            cancelPostBondConnect()
            mainHandler.removeCallbacks(bondingTimeoutRunnable)
            desiredTarget = null
            connectAttemptCount = 0
            lastConnectFailed = false
            if (pairingModeActive) {
                listener.onStatusChanged(false, false, true, "Pairing Ready", "Pair phone from TV Bluetooth Settings")
            } else {
                listener.onStatusChanged(false, false, false, null, "Pairing cancelled")
            }
            return
        }

        if (affected) {
            if (pairingModeActive) {
                listener.onStatusChanged(false, false, true, "Pairing Ready", "Pair phone from TV Bluetooth Settings")
            } else {
                listener.onStatusChanged(false, false, false, null, "Unpaired $name")
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnectAddressIfConnected(address: String) {
        val host = connectedHost
        val hid = hidDevice
        if (host != null && host.address == address) {
            BtDebugLog.log("BT", "disconnectAddressIfConnected(${safeName(host)}) before unpair")
            cancelStableReset()
            connectedHost = null
            consecutiveSendFailures.set(0)
            try {
                if (hid != null) {
                    hid.sendReport(host, REPORT_ID_MOUSE, ByteArray(4))
                    hid.sendReport(host, REPORT_ID_KEYBOARD, ByteArray(8))
                    hid.sendReport(host, REPORT_ID_CONSUMER, ByteArray(2))
                    hid.disconnect(host)
                }
            } catch (_: Exception) {
            }
        }
        if (desiredTarget?.address == address) {
            earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
            earlyReconnectRunnable = null
            cancelPostBondConnect()
            mainHandler.removeCallbacks(retryRunnable)
            mainHandler.removeCallbacks(connectTimeoutRunnable)
            desiredTarget = null
            connectAttemptCount = 0
            awaitingTvIncoming = false
            lastConnectionWasFromTvWait = false
        }
    }

    /**
     * Full clean Bluetooth HID stack reset:
     * Tears down stale proxy/SDP completely, waits 450ms, re-registers fresh HID profile,
     * and optionally reconnects to the target TV. Does NOT affect Wi-Fi!
     */
    @SuppressLint("MissingPermission")
    fun hardResetAndReconnect(targetAddress: String?) {
        val adapter = btAdapter
        if (adapter == null || !adapter.isEnabled) {
            listener.onStatusChanged(false, false, false, null, "Turn ON Bluetooth first")
            return
        }

        mainHandler.removeCallbacksAndMessages(null)
        manualDisconnectInProgress = true
        pairingModeActive = false
        pendingPairingWhenBtOn = false
        awaitingTvIncoming = false
        earlyDropReconnectUsed = false
        earlyReconnectRunnable = null
        postBondConnectRunnable = null
        refreshingSdpForRetry = false
        lastConnectFailed = false
        bondingDeviceAddress = null
        desiredTarget = null
        connectAttemptCount = 0
        if (!targetAddress.isNullOrBlank()) {
            lastAttemptedAddress = targetAddress
        }

        listener.onStatusChanged(false, true, false, "Bluetooth", "Connecting...")

        val newGen = proxyGeneration.incrementAndGet()
        BtDebugLog.log("BT", "hardResetAndReconnect(target=${targetAddress ?: "none"}, bump gen->$newGen)")
        val oldHid = hidDevice
        val oldHost = connectedHost
        connectedHost = null

        if (oldHid != null) {
            try {
                if (oldHost != null) {
                    oldHid.sendReport(oldHost, REPORT_ID_MOUSE, ByteArray(4))
                    oldHid.sendReport(oldHost, REPORT_ID_KEYBOARD, ByteArray(8))
                    oldHid.sendReport(oldHost, REPORT_ID_CONSUMER, ByteArray(2))
                    oldHid.disconnect(oldHost)
                }
            } catch (_: Exception) {
            }
            try {
                if (isRegistered.getAndSet(false)) {
                    oldHid.unregisterApp()
                }
            } catch (_: Exception) {
            }
            try {
                adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, oldHid)
            } catch (_: Exception) {
            }
        }
        hidDevice = null
        isProxyRequested.set(false)

        mainHandler.postDelayed({
            manualDisconnectInProgress = false
            if (!targetAddress.isNullOrBlank()) {
                connectToAddressInternal(targetAddress, allowAutoReset = false)
            } else {
                prepareAndRegister(forceRefresh = false)
            }
        }, 450L)
    }

    @SuppressLint("MissingPermission")
    fun enterPairingMode() {
        val adapter = btAdapter
        if (adapter == null) {
            listener.onStatusChanged(false, false, false, null, "Bluetooth not supported")
            return
        }
        val nowMs = SystemClock.uptimeMillis()
        if (pairingModeActive && (nowMs - lastEnterPairingAtMs) < 1200L) {
            BtDebugLog.log("BT", "enterPairingMode duplicate ignored (within 1200ms)")
            return
        }
        lastEnterPairingAtMs = nowMs
        BtDebugLog.log("BT", "enterPairingMode(btEnabled=${adapter.isEnabled})")
        manualDisconnectInProgress = false
        pairingModeActive = true
        awaitingTvIncoming = false
        lastConnectionWasFromTvWait = false
        earlyDropReconnectUsed = false
        zombieReconnectUsed = false
        resetRapidDropTracker()
        earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        earlyReconnectRunnable = null
        cancelPostBondConnect()
        lastConnectFailed = false
        bondingDeviceAddress = null
        desiredTarget = null
        connectAttemptCount = 0
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(connectTimeoutRunnable)
        mainHandler.removeCallbacks(bondingTimeoutRunnable)

        if (!adapter.isEnabled) {
            pendingPairingWhenBtOn = true
            listener.onStatusChanged(false, false, true, "Pairing Ready", "Allow Bluetooth to turn ON")
            return
        }
        pendingPairingWhenBtOn = false
        val activeHost = connectedHost ?: findAlreadyConnectedHost()
        if (activeHost != null) {
            BtDebugLog.log("BT", "enterPairingMode while already connected to ${safeName(activeHost)} -> keeping HID link alive")
            connectedHost = activeHost
            listener.onStatusChanged(false, false, true, "Pairing Ready", "Pair phone from TV Bluetooth Settings")
            return
        }
        prepareAndRegister(forceRefresh = true)
    }

    @SuppressLint("MissingPermission")
    fun prepareAndRegister(forceRefresh: Boolean = false) {
        val adapter = btAdapter
        if (adapter == null || !adapter.isEnabled) {
            listener.onStatusChanged(false, false, false, null, "Turn ON Bluetooth first")
            return
        }
        manualDisconnectInProgress = false
        val existing = hidDevice
        if (existing != null) {
            if (!isRegistered.get()) {
                registerHidApp(existing)
            } else if (forceRefresh && !isAnyBondingActive()) {
                refreshingSdpForRetry = true
                try {
                    existing.unregisterApp()
                } catch (_: Exception) {
                    refreshingSdpForRetry = false
                    registerHidApp(existing)
                }
            } else {
                val host = findAlreadyConnectedHost()
                if (host != null) {
                    connectedHost = host
                    lastAttemptedAddress = host.address
                    pairingModeActive = false
                    pendingPairingWhenBtOn = false
                    awaitingTvIncoming = false
                    lastConnectFailed = false
                    listener.onStatusChanged(true, false, false, safeName(host), "Connected • Mouse & Remote")
                } else if (pairingModeActive) {
                    listener.onStatusChanged(
                        false,
                        false,
                        true,
                        "Pairing Ready",
                        "Pair phone from TV Bluetooth Settings"
                    )
                }
            }
            return
        }
        if (isProxyRequested.compareAndSet(false, true)) {
            val gen = proxyGeneration.incrementAndGet()
            BtDebugLog.log("BT", "Requesting HID profile proxy (gen=$gen)")
            val ok = adapter.getProfileProxy(context, createProfileListener(gen), BluetoothProfile.HID_DEVICE)
            if (!ok) {
                isProxyRequested.set(false)
                BtDebugLog.log("BT", "getProfileProxy returned false!")
                listener.onStatusChanged(false, false, false, null, "Phone does not support Bluetooth HID")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerHidApp(hid: BluetoothHidDevice) {
        cancelHidRegisterRetry()
        try {
            val modelTag = Build.MODEL?.trim()?.take(14).orEmpty()
            val sdpName = if (modelTag.isNotBlank()) "Control BT $modelTag" else "Control BT Remote"
            val subLabel = "COMBO"
            val sdp = BluetoothHidDeviceAppSdpSettings(
                sdpName,
                "Wireless Mouse, Keyboard & TV Remote",
                "ControlBT",
                BluetoothHidDevice.SUBCLASS1_COMBO,
                COMPOSITE_HID_DESCRIPTOR
            )
            val ok = hid.registerApp(sdp, null, null, callbackExecutor, hidCallback)
            BtDebugLog.log("BT", "registerHidApp(name='$sdpName', sub=$subLabel, qos=DEFAULT, try=${hidRegisterRetryCount + 1}/$MAX_HID_REGISTER_RETRIES) -> ok=$ok")
            if (ok) {
                hidRegisterRetryCount = 0
                return
            }

            if (hidRegisterRetryCount == 0 && !isAnyBondingActive()) {
                try {
                    hid.unregisterApp()
                } catch (_: Exception) {
                }
            }
            hidRegisterRetryCount++
            if (hidRegisterRetryCount <= MAX_HID_REGISTER_RETRIES) {
                val delayMs = 550L + (hidRegisterRetryCount * 450L)
                BtDebugLog.log("BT", "Scheduling HID register retry #$hidRegisterRetryCount in ${delayMs}ms")
                val retryTask = Runnable {
                    hidRegisterRetryRunnable = null
                    if (manualDisconnectInProgress || isRegistered.get() || btAdapter?.isEnabled != true) {
                        return@Runnable
                    }
                    if (hidRegisterRetryCount == 4) {
                        // Fresh HID proxy re-bind on Android 15/16 if BT service was still waking up!
                        BtDebugLog.log("BT", "Re-binding fresh HID profile proxy after 3 failed register attempts")
                        resetProxySilently()
                        mainHandler.postDelayed({
                            if (!manualDisconnectInProgress && !isRegistered.get() && btAdapter?.isEnabled == true) {
                                prepareAndRegister(forceRefresh = false)
                            }
                        }, 450L)
                    } else {
                        val currentHid = hidDevice
                        if (currentHid != null) {
                            registerHidApp(currentHid)
                        } else {
                            prepareAndRegister(forceRefresh = false)
                        }
                    }
                }
                hidRegisterRetryRunnable = retryTask
                mainHandler.postDelayed(retryTask, delayMs)
            } else {
                BtDebugLog.log("BT", "HID registration exhausted $MAX_HID_REGISTER_RETRIES retries")
                hidRegisterRetryCount = 0
                listener.onStatusChanged(false, false, pairingModeActive, null, "Bluetooth HID busy • Retry")
            }
        } catch (e: Exception) {
            BtDebugLog.log("BT", "registerHidApp err: ${e.message}")
            listener.onStatusChanged(false, false, false, null, "BT init failed")
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToAddress(address: String) {
        connectToAddressInternal(address, allowAutoReset = true)
    }

    @SuppressLint("MissingPermission")
    private fun connectToAddressInternal(
        address: String,
        allowAutoReset: Boolean,
        isEarlyReconnect: Boolean = false
    ) {
        val adapter = btAdapter
        if (adapter == null || !adapter.isEnabled) {
            listener.onStatusChanged(false, false, false, null, "Turn ON Bluetooth first")
            return
        }

        // If previous attempt failed or hung, automatically do a clean proxy reset (replaces manual X -> ↻!)
        if (allowAutoReset && connectedHost == null && (lastConnectFailed || desiredTarget != null)) {
            hardResetAndReconnect(address)
            return
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (_: Exception) {
            listener.onStatusChanged(false, false, false, null, "Invalid Bluetooth device")
            return
        }

        // Strict Bonded-Only Gate: NEVER call hid.connect() on an unpaired/ghost device!
        if (!isDeviceBondedOrBonding(device)) {
            BtDebugLog.log("BT", "Refused connect: ${safeName(device)} ($address) is not paired (bond=NONE)")
            desiredTarget = null
            connectAttemptCount = 0
            lastConnectFailed = false
            listener.onStatusChanged(false, false, false, null, "Device unpaired • Tap Bluetooth icon")
            return
        }

        earlyReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        earlyReconnectRunnable = null
        cancelPostBondConnect()
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(connectTimeoutRunnable)
        mainHandler.removeCallbacks(bondingTimeoutRunnable)
        manualDisconnectInProgress = false
        pairingModeActive = false
        pendingPairingWhenBtOn = false
        awaitingTvIncoming = false
        refreshingSdpForRetry = false
        lastConnectFailed = false
        if (!isEarlyReconnect) {
            earlyDropReconnectUsed = false
            }
        bondingDeviceAddress = null
        desiredTarget = device
        lastAttemptedAddress = device.address
        connectAttemptCount = 0

        if (connectedHost?.address == device.address) {
            desiredTarget = null
            listener.onStatusChanged(true, false, false, safeName(device), "Connected • Mouse & Remote")
            return
        }

        if (hidDevice != null && isRegistered.get()) {
            attemptConnectNow(device)
        } else {
            listener.onStatusChanged(false, true, false, safeName(device), "Connecting...")
            armConnectTimeout()
            prepareAndRegister(forceRefresh = false)
        }
    }

    @SuppressLint("MissingPermission")
    private fun attemptConnectNow(device: BluetoothDevice) {
        val hid = hidDevice ?: return
        if (bondingDeviceAddress != null || isDeviceCurrentlyBonding(device)) {
            onDeviceBonding(device)
            return
        }
        if (!isDeviceBondedOrBonding(device)) {
            BtDebugLog.log("BT", "Aborted hid.connect: ${safeName(device)} is not paired (bond=NONE)")
            desiredTarget = null
            connectAttemptCount = 0
            listener.onStatusChanged(false, false, false, null, "Device unpaired • Tap Bluetooth icon")
            return
        }

        connectAttemptCount++
        val name = safeName(device)
        try {
            safeCancelDiscovery()
            connectedHost?.let { old ->
                if (old.address != device.address) {
                    try {
                        hid.disconnect(old)
                    } catch (_: Exception) {
                    }
                }
            }
            val label = if (connectAttemptCount > 1) {
                "Retrying ($connectAttemptCount/$MAX_CONNECT_ATTEMPTS)..."
            } else {
                "Connecting..."
            }
            listener.onStatusChanged(false, true, false, name, label)
            armConnectTimeout()

            val bondStr = when (device.bondState) {
                BluetoothDevice.BOND_BONDED -> "BONDED"
                BluetoothDevice.BOND_BONDING -> "BONDING"
                else -> "NONE"
            }
            val prevConnState = try { hid.getConnectionState(device) } catch (_: Exception) { -1 }
            val shortUuids = try {
                device.uuids?.map { u -> u.uuid.toString().substring(4, 8).uppercase() }?.distinct()?.take(6)?.joinToString(",")
                    ?.ifBlank { "none" } ?: "null"
            } catch (_: Exception) {
                "err"
            }
            val ok = hid.connect(device)
            BtDebugLog.log("BT", "hid.connect($name, attempt=$connectAttemptCount/$MAX_CONNECT_ATTEMPTS, bond=$bondStr, st=$prevConnState, uuids=[$shortUuids]) -> ok=$ok")
            if (!ok) {
                mainHandler.removeCallbacks(connectTimeoutRunnable)
                if (connectAttemptCount < MAX_CONNECT_ATTEMPTS) {
                    mainHandler.removeCallbacks(retryRunnable)
                    mainHandler.postDelayed(retryRunnable, 1000L)
                } else {
                    triggerTvConnectFallback()
                }
            }
        } catch (e: Exception) {
            mainHandler.removeCallbacks(connectTimeoutRunnable)
            desiredTarget = null
            connectAttemptCount = 0
            lastConnectFailed = true
            listener.onStatusChanged(false, false, false, null, "Connect error")
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleSendReportResult(ok: Boolean, host: BluetoothDevice) {
        if (ok) {
            consecutiveSendFailures.set(0)
            return
        }
        if (manualDisconnectInProgress || connectedHost?.address != host.address) return
        val fails = consecutiveSendFailures.incrementAndGet()
        if (fails == 1 || fails == ZOMBIE_FAIL_THRESHOLD) {
            BtDebugLog.log("BT", "sendReport returned false ($fails/$ZOMBIE_FAIL_THRESHOLD) -> ${safeName(host)}")
        }
        if (fails >= ZOMBIE_FAIL_THRESHOLD && zombieRecoveryInFlight.compareAndSet(false, true)) {
            consecutiveSendFailures.set(0)
            mainHandler.post {
                if (manualDisconnectInProgress || connectedHost?.address != host.address) {
                    zombieRecoveryInFlight.set(false)
                    return@post
                }
                val name = safeName(host)
                if (!zombieReconnectUsed) {
                    zombieReconnectUsed = true
                    BtDebugLog.log("BT", "Zombie HID link detected ($name) -> auto-recovering connection")
                    listener.onStatusChanged(false, true, false, name, "Refreshing connection...")
                    val hid = hidDevice
                    connectedHost = null
                    try {
                        hid?.disconnect(host)
                    } catch (_: Exception) {
                    }
                    mainHandler.postDelayed({
                        zombieRecoveryInFlight.set(false)
                        if (!manualDisconnectInProgress && connectedHost == null) {
                            connectToAddressInternal(host.address, allowAutoReset = false, isEarlyReconnect = true)
                        }
                    }, 900L)
                } else {
                    BtDebugLog.log("BT", "Zombie HID link persisted after retry ($name) -> suggesting Re-Pair")
                    zombieRecoveryInFlight.set(false)
                    val hid = hidDevice
                    connectedHost = null
                    try {
                        hid?.disconnect(host)
                    } catch (_: Exception) {
                    }
                    triggerRepairSuggestion(host, "TV not responding • Re-pair TV")
                }
            }
        }
    }

    private fun enqueueHidTx(host: BluetoothDevice, isHighFreq: Boolean, block: () -> Unit) {
        val now = SystemClock.uptimeMillis()
        val inFlightStart = txInFlightStartMs.get()
        if (inFlightStart > 0L && (now - inFlightStart) >= STUCK_TX_WATCHDOG_MS) {
            BtDebugLog.log("TX", "WATCHDOG: sendReport stalled ${now - inFlightStart}ms -> resetting TX worker")
            txInFlightStartMs.set(0L)
            pendingTxCount.set(0)
            val oldExec = sendExecutor
            sendExecutor = Executors.newSingleThreadExecutor()
            try {
                oldExec.shutdownNow()
            } catch (_: Exception) {
            }
            handleSendReportResult(false, host)
        }

        // Prevent rapid touchpad moves from piling up behind 2.4GHz bursts and starving key taps
        if (isHighFreq && pendingTxCount.get() >= 4) {
            return
        }

        pendingTxCount.incrementAndGet()
        try {
            sendExecutor.execute {
                val startedAt = SystemClock.uptimeMillis()
                txInFlightStartMs.set(startedAt)
                try {
                    block()
                } finally {
                    txInFlightStartMs.compareAndSet(startedAt, 0L)
                    if (pendingTxCount.decrementAndGet() < 0) {
                        pendingTxCount.set(0)
                    }
                }
            }
        } catch (_: Exception) {
            if (pendingTxCount.decrementAndGet() < 0) {
                pendingTxCount.set(0)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun sendMouseMove(dx: Int, dy: Int, wheel: Int = 0) {
        val host = connectedHost ?: return
        val hid = hidDevice ?: return
        val cx = dx.coerceIn(-127, 127).toByte()
        val cy = dy.coerceIn(-127, 127).toByte()
        val cw = wheel.coerceIn(-127, 127).toByte()
        enqueueHidTx(host, isHighFreq = true) {
            try {
                val ok = hid.sendReport(host, REPORT_ID_MOUSE, byteArrayOf(0x00, cx, cy, cw))
                val now = SystemClock.uptimeMillis()
                if (!ok || (now - lastMouseTxLogMs.get()) >= MOUSE_TX_LOG_INTERVAL_MS) {
                    lastMouseTxLogMs.set(now)
                    BtDebugLog.log("TX", "mouse dx=$cx dy=$cy wh=$cw -> ok=$ok")
                }
                handleSendReportResult(ok, host)
            } catch (_: Exception) {
                handleSendReportResult(false, host)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun sendMouseClick(buttonMask: Byte) {
        val host = connectedHost ?: return
        val hid = hidDevice ?: return
        enqueueHidTx(host, isHighFreq = false) {
            val t0 = SystemClock.uptimeMillis()
            try {
                val okDown = hid.sendReport(host, REPORT_ID_MOUSE, byteArrayOf(buttonMask, 0, 0, 0))
                var okUp = false
                if (okDown) {
                    Thread.sleep(MOUSE_CLICK_HOLD_MS)
                    okUp = hid.sendReport(host, REPORT_ID_MOUSE, byteArrayOf(0x00, 0, 0, 0))
                }
                val dt = SystemClock.uptimeMillis() - t0
                BtDebugLog.log("TX", "click mask=$buttonMask -> down=$okDown up=$okUp (${dt}ms)")
                handleSendReportResult(okDown && okUp, host)
            } catch (_: Exception) {
                handleSendReportResult(false, host)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun sendKey(keyCode: Byte, modifier: Byte = 0x00) {
        val host = connectedHost ?: return
        val hid = hidDevice ?: return
        enqueueHidTx(host, isHighFreq = false) {
            val t0 = SystemClock.uptimeMillis()
            try {
                val okDown = hid.sendReport(
                    host,
                    REPORT_ID_KEYBOARD,
                    byteArrayOf(modifier, 0x00, keyCode, 0, 0, 0, 0, 0)
                )
                var okUp = false
                if (okDown) {
                    Thread.sleep(KEY_HOLD_MS)
                    okUp = hid.sendReport(host, REPORT_ID_KEYBOARD, ByteArray(8))
                }
                val dt = SystemClock.uptimeMillis() - t0
                val hex = String.format("%02X", keyCode.toInt() and 0xFF)
                BtDebugLog.log("TX", "key=0x$hex mod=$modifier -> down=$okDown up=$okUp (${dt}ms)")
                handleSendReportResult(okDown && okUp, host)
            } catch (_: Exception) {
                handleSendReportResult(false, host)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun sendConsumerKey(usageCode: Int) {
        val host = connectedHost ?: return
        val hid = hidDevice ?: return
        val low = (usageCode and 0xFF).toByte()
        val high = ((usageCode shr 8) and 0xFF).toByte()
        enqueueHidTx(host, isHighFreq = false) {
            val t0 = SystemClock.uptimeMillis()
            try {
                val okDown = hid.sendReport(host, REPORT_ID_CONSUMER, byteArrayOf(low, high))
                var okUp = false
                if (okDown) {
                    Thread.sleep(CONSUMER_HOLD_MS)
                    okUp = hid.sendReport(host, REPORT_ID_CONSUMER, byteArrayOf(0x00, 0x00))
                }
                val dt = SystemClock.uptimeMillis() - t0
                val hex = String.format("%04X", usageCode and 0xFFFF)
                BtDebugLog.log("TX", "cons=0x$hex -> down=$okDown up=$okUp (${dt}ms)")
                handleSendReportResult(okDown && okUp, host)
            } catch (_: Exception) {
                handleSendReportResult(false, host)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun sendText(text: String) {
        val host = connectedHost ?: return
        val hid = hidDevice ?: return
        enqueueHidTx(host, isHighFreq = false) {
            var sent = 0
            for (ch in text) {
                val mapped = charToHidKey(ch) ?: continue
                try {
                    val okDown = hid.sendReport(
                        host,
                        REPORT_ID_KEYBOARD,
                        byteArrayOf(mapped.first, 0x00, mapped.second, 0, 0, 0, 0, 0)
                    )
                    if (!okDown) {
                        handleSendReportResult(false, host)
                        break
                    }
                    Thread.sleep(TEXT_KEY_HOLD_MS)
                    val okUp = hid.sendReport(host, REPORT_ID_KEYBOARD, ByteArray(8))
                    handleSendReportResult(okUp, host)
                    if (!okUp) break
                    sent++
                    Thread.sleep(TEXT_KEY_GAP_MS)
                } catch (_: Exception) {
                    handleSendReportResult(false, host)
                    break
                }
            }
            BtDebugLog.log("TX", "text len=${text.length} sent=$sent")
        }
    }

    /**
     * Clean user disconnect: sends release reports and disconnects ONLY the host link
     * while keeping the Bluetooth HID profile calmly registered (NEVER calls unregisterApp()
     * or closeProfileProxy()!). This completely prevents Google TV's 20-30ms post-disconnect
     * drop cycle and allows instant reconnect from either Phone or TV.
     */
    @SuppressLint("MissingPermission")
    fun disconnectSoft() {
        val pendingTarget = desiredTarget
        val hid = hidDevice
        val host = connectedHost
        connectedHost = null

        manualDisconnectInProgress = true
        pairingModeActive = false
        pendingPairingWhenBtOn = false
        awaitingTvIncoming = false
        lastConnectionWasFromTvWait = false
        earlyDropReconnectUsed = false
        zombieReconnectUsed = false
        resetRapidDropTracker()
        consecutiveSendFailures.set(0)
        zombieRecoveryInFlight.set(false)
        txInFlightStartMs.set(0L)
        pendingTxCount.set(0)
        earlyReconnectRunnable = null
        postBondConnectRunnable = null
        stableResetRunnable = null
        hidRegisterRetryRunnable = null
        anyBondingClearRunnable = null
        hidRegisterRetryCount = 0
        anyBondingAddress = null
        refreshingSdpForRetry = false
        lastConnectFailed = false
        bondingDeviceAddress = null
        mainHandler.removeCallbacksAndMessages(null)
        desiredTarget = null
        connectAttemptCount = 0

        val targetToDisconnect = host ?: pendingTarget
        BtDebugLog.log(
            "BT",
            "disconnectSoft(host=${targetToDisconnect?.let { safeName(it) } ?: "none"}, keepHidReg=${isRegistered.get()})"
        )

        if (hid != null && targetToDisconnect != null) {
            try {
                if (host != null) {
                    hid.sendReport(host, REPORT_ID_MOUSE, ByteArray(4))
                    hid.sendReport(host, REPORT_ID_KEYBOARD, ByteArray(8))
                    hid.sendReport(host, REPORT_ID_CONSUMER, ByteArray(2))
                }
                hid.disconnect(targetToDisconnect)
            } catch (_: Exception) {
            }
        }

        // After disconnect events settle (800ms), clear manualDisconnectInProgress so
        // HID stays calmly awake for future Phone ↻ or TV-initiated reconnects!
        mainHandler.postDelayed({
            if (connectedHost == null && desiredTarget == null) {
                manualDisconnectInProgress = false
            }
        }, 800L)
    }

    @SuppressLint("MissingPermission")
    fun disconnectAndRelease() {
        manualDisconnectInProgress = true
        pairingModeActive = false
        pendingPairingWhenBtOn = false
        awaitingTvIncoming = false
        lastConnectionWasFromTvWait = false
        earlyDropReconnectUsed = false
        zombieReconnectUsed = false
        consecutiveSendFailures.set(0)
        zombieRecoveryInFlight.set(false)
        txInFlightStartMs.set(0L)
        pendingTxCount.set(0)
        earlyReconnectRunnable = null
        postBondConnectRunnable = null
        stableResetRunnable = null
        hidRegisterRetryRunnable = null
        anyBondingClearRunnable = null
        hidRegisterRetryCount = 0
        anyBondingAddress = null
        refreshingSdpForRetry = false
        lastConnectFailed = false
        bondingDeviceAddress = null
        mainHandler.removeCallbacksAndMessages(null)
        desiredTarget = null
        connectAttemptCount = 0

        proxyGeneration.incrementAndGet()
        BtDebugLog.log("BT", "disconnectAndRelease()")
        val hid = hidDevice
        val host = connectedHost
        connectedHost = null

        if (hid != null) {
            try {
                if (host != null) {
                    hid.sendReport(host, REPORT_ID_MOUSE, ByteArray(4))
                    hid.sendReport(host, REPORT_ID_KEYBOARD, ByteArray(8))
                    hid.sendReport(host, REPORT_ID_CONSUMER, ByteArray(2))
                    hid.disconnect(host)
                }
            } catch (_: Exception) {
            }
            try {
                if (isRegistered.getAndSet(false)) {
                    hid.unregisterApp()
                }
            } catch (_: Exception) {
            }
            try {
                btAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
            } catch (_: Exception) {
            }
        }
        hidDevice = null
        isProxyRequested.set(false)
    }
}

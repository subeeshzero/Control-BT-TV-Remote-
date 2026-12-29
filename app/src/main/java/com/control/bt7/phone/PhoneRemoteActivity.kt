package com.control.bt7.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.animation.DecelerateInterpolator
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.control.bt7.R
import com.control.bt7.adb.HotspotTvScanner
import com.control.bt7.bt.BtDebugLog
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class PhoneRemoteActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("control_bt_v10_prefs", MODE_PRIVATE) }
    private val scanExecutor = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val btRepeatHandler = Handler(Looper.getMainLooper())
    private val mouseFlushHandler = Handler(Looper.getMainLooper())
    private var mouseAccumX = 0f
    private var mouseAccumY = 0f
    private var mouseFlushScheduled = false

    private var uiReady = false
    private var activeTab = 1 // 0 = Wi-Fi Remote, 1 = Bluetooth Remote & Mouse
    private var btCenterIsDpad = true
    private var keyboardDrawerOpen = false
    private var liveTypingEnabled = false
    private var backspaceRepeatTask: Runnable? = null
    private var mouseSensitivity = 1.6f
    private var isMouseSpeedLocked = true
    private var pendingBtDialogAfterPerm = false
    private var pendingDiscoverableAfterPerm = false

    private var wifiWaitingAuth = false
    private var wifiStatusMessage = "Tap Search icon to connect"
    private var btConnecting = false
    private var btPairingMode = false
    private var btTvConnectDialog: AlertDialog? = null
    private var btDevicesDialog: AlertDialog? = null
    private var btPairGuideDialog: AlertDialog? = null
    private var btRepairDialog: AlertDialog? = null
    private var debugLogDialog: AlertDialog? = null
    private var debugLogListener: (() -> Unit)? = null
    private var statusTapCount = 0
    private var lastStatusTapMs = 0L
    private var btDevicesDialogRefresh: (() -> Unit)? = null
    private var btPairGuideStatusRefresh: (() -> Unit)? = null
    private var btUnpairConfirmDialog: AlertDialog? = null
    private var btStatusMessage = "Tap Bluetooth icon to connect"

    private val discoverableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // ACTION_REQUEST_DISCOVERABLE returns duration (> 0) when Allowed, or RESULT_CANCELED (0) when Denied!
        BtDebugLog.log("UI", "Discoverable result=${result.resultCode}")
        if (result.resultCode != Activity.RESULT_CANCELED) {
            if (hasBtConnectPermission()) {
                btPairingMode = true
                BluetoothMouseService.startPairingMode(this)
            }
            showBtPairGuideDialog()
        } else {
            Toast.makeText(this, "Allow visibility so your TV can find this phone", Toast.LENGTH_SHORT).show()
        }
    }

    private val btEnableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val enabledNow = result.resultCode == Activity.RESULT_OK || (try { btAdapter?.isEnabled == true } catch (_: Exception) { false })
        BtDebugLog.log("UI", "Direct BT enable result=${result.resultCode} enabled=$enabledNow")
        if (enabledNow) {
            prepareBluetoothSilentlyIfAllowed()
            syncBluetoothStateOnReturn(fromOnStart = false)
            refreshAllUi()
            if (btDevicesDialog?.isShowing == true) {
                btDevicesDialogRefresh?.invoke()
            }
        } else {
            Toast.makeText(this, "Turn ON Bluetooth to connect", Toast.LENGTH_SHORT).show()
        }
    }

    private lateinit var rootContainer: ViewGroup

    // Single Live Top Status Bar
    private lateinit var topStatusDot: View
    private lateinit var tvTopStatusTitle: TextView
    private lateinit var tvTopStatusSub: TextView
    private lateinit var btnTopQuickReconnect: ImageButton
    private lateinit var btnTopAction: ImageButton
    private lateinit var btnTopDisconnect: ImageButton

    // Unified 3-Icon Bar + Single-Line Smart Keyboard Drawer
    private lateinit var navTabBar: LinearLayout
    private lateinit var tabRemote: ImageButton
    private lateinit var tabMouse: ImageButton
    private lateinit var btnKeyboardToggle: ImageButton
    private lateinit var keyboardDrawer: LinearLayout
    private lateinit var btnLiveTypingToggle: TextView
    private lateinit var etTypeInput: TvLiveEditText
    private lateinit var btnSendText: ImageButton
    private lateinit var btnKeyboardClose: ImageButton
    private lateinit var keyboardHiddenRows: List<View>

    // Panels & Control Lists
    private lateinit var panelRemote: LinearLayout
    private lateinit var panelMouse: LinearLayout
    private lateinit var wifiRemoteViews: List<View>
    private lateinit var btControlViews: List<View>
    private lateinit var btDimContainers: List<View>
    private lateinit var btnSpeedLock: ImageButton

    // Bluetooth Center Controls
    private lateinit var btSpeedRow: LinearLayout
    private lateinit var tvBtDpadHint: TextView
    private lateinit var tvMouseSpeed: TextView
    private lateinit var seekMouseSpeed: SeekBar
    private lateinit var ivBtCenterModeIcon: ImageView
    private lateinit var mouseTouchpadArea: FrameLayout
    private lateinit var wifiDpad: ProDpadView
    private lateinit var btDpad: ProDpadView
    private var btDpadRepeatTask: Runnable? = null
    private lateinit var btnBtYouTube: ImageButton

    companion object {
        private const val KEY_HOME = 3
        private const val KEY_BACK = 4
        private const val KEY_DPAD_UP = 19
        private const val KEY_DPAD_DOWN = 20
        private const val KEY_DPAD_LEFT = 21
        private const val KEY_DPAD_RIGHT = 22
        private const val KEY_DPAD_CENTER = 23
        private const val KEY_VOL_UP = 24
        private const val KEY_VOL_DOWN = 25
        private const val KEY_ENTER = 66
        private const val KEY_DEL = 67
        private const val KEY_MEDIA_PLAY_PAUSE = 85
        private const val KEY_MEDIA_NEXT = 87
        private const val KEY_MEDIA_PREV = 88
        private const val KEY_MUTE = 164
    }

    private val wifiStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val connected = intent?.getBooleanExtra(AdbRemoteService.EXTRA_CONNECTED, false) ?: false
            wifiWaitingAuth = intent?.getBooleanExtra(AdbRemoteService.EXTRA_WAITING_AUTH, false) ?: false
            val tvName = intent?.getStringExtra(AdbRemoteService.EXTRA_TV_NAME)
            val msg = intent?.getStringExtra(AdbRemoteService.EXTRA_MESSAGE) ?: ""
            wifiStatusMessage = msg.ifBlank {
                if (connected) AdbRemoteService.currentIp ?: "Connected" else "Tap Search icon to connect"
            }

            if (connected) {
                val ip = AdbRemoteService.currentIp
                if (!ip.isNullOrBlank() && !tvName.isNullOrBlank()) {
                    prefs.edit().putString("tv_name_$ip", tvName).apply()
                }
            }
            if (uiReady) {
                refreshAllUi()
                if (btDevicesDialog?.isShowing == true) {
                    btDevicesDialogRefresh?.invoke()
                }
                if (btPairGuideDialog?.isShowing == true) {
                    btPairGuideStatusRefresh?.invoke()
                }
            }
        }
    }

    private val btListLiveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!uiReady) return
            getValidLastBondedBtAddress()
            if (btDevicesDialog?.isShowing == true) {
                btDevicesDialogRefresh?.invoke()
            }
            if (btPairGuideDialog?.isShowing == true) {
                btPairGuideStatusRefresh?.invoke()
            }
            refreshAllUi()
        }
    }

    private val btStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val connected = intent?.getBooleanExtra(BluetoothMouseService.EXTRA_CONNECTED, false) ?: false
            btConnecting = intent?.getBooleanExtra(BluetoothMouseService.EXTRA_CONNECTING, false) ?: false
            btPairingMode = intent?.getBooleanExtra(BluetoothMouseService.EXTRA_PAIRING_MODE, false) ?: false
            val suggestTvConnect = intent?.getBooleanExtra(BluetoothMouseService.EXTRA_SUGGEST_TV_CONNECT, false) ?: false
            val suggestRepair = intent?.getBooleanExtra(BluetoothMouseService.EXTRA_SUGGEST_REPAIR, false) ?: false
            val devName = intent?.getStringExtra(BluetoothMouseService.EXTRA_DEVICE_NAME)
            val msg = intent?.getStringExtra(BluetoothMouseService.EXTRA_MESSAGE) ?: ""
            btStatusMessage = msg.ifBlank {
                when {
                    connected -> "Connected • Mouse & Remote"
                    btPairingMode -> "Pair phone from TV Bluetooth Settings"
                    else -> "Tap Bluetooth icon to connect"
                }
            }
            if (connected) {
                dismissBtTvConnectHelpDialog()
                dismissBtPairGuideDialog()
                dismissBtRepairGuideDialog()
                try {
                    btDevicesDialog?.dismiss()
                } catch (_: Exception) {
                }
            } else if (suggestRepair && uiReady) {
                dismissBtTvConnectHelpDialog()
                dismissBtPairGuideDialog()
                showBtRepairGuideDialog(devName)
            } else if (suggestTvConnect && uiReady) {
                dismissBtPairGuideDialog()
                dismissBtRepairGuideDialog()
                showBtTvConnectHelpDialog()
            }
            if (!connected && !btConnecting) {
                btRepeatHandler.removeCallbacksAndMessages(null)
                mouseFlushHandler.removeCallbacksAndMessages(null)
                mouseFlushScheduled = false
                mouseAccumX = 0f
                mouseAccumY = 0f
            }
            if (uiReady) {
                refreshAllUi()
                if (btDevicesDialog?.isShowing == true) {
                    btDevicesDialogRefresh?.invoke()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_phone_remote)
            val askedNotifPerm = requestNotificationPermissionIfNeeded()
            if (!askedNotifPerm) {
                promptBatteryOptimizationOnceIfNeeded()
            }
            bindViews()
            setupTabsAndKeyboardDrawer()
            setupRemoteButtons()
            setupKeyboardBarActions()
            setupBluetoothTab()
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (keyboardDrawerOpen) {
                        toggleKeyboardDrawer(false, animate = true)
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            })
            uiReady = true
            refreshAllUi()
        } catch (t: Throwable) {
            uiReady = false
            showStartupErrorScreen(t)
        }
    }

    private fun showStartupErrorScreen(t: Throwable) {
        val stack = android.util.Log.getStackTraceString(t)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad * 2, pad, pad)
        }
        val title = TextView(this).apply {
            text = "Startup Error Detected"
            setTextColor(Color.parseColor("#EF4444"))
            textSize = 18f
        }
        val copyBtn = Button(this).apply {
            text = "Copy Error Log"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2563EB"))
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("ControlBT Error", stack))
                Toast.makeText(this@PhoneRemoteActivity, "Error copied!", Toast.LENGTH_SHORT).show()
            }
        }
        val detail = TextView(this).apply {
            text = stack
            setTextColor(Color.parseColor("#E5E7EB"))
            textSize = 12f
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(detail) }
        root.addView(title)
        root.addView(copyBtn)
        root.addView(scroll)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        if (!uiReady) return
        try {
            ContextCompat.registerReceiver(
                this,
                wifiStatusReceiver,
                IntentFilter(AdbRemoteService.BROADCAST_STATUS),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            ContextCompat.registerReceiver(
                this,
                btStatusReceiver,
                IntentFilter(BluetoothMouseService.BROADCAST_BT_STATUS),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            val btLiveFilter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(
                this,
                btListLiveReceiver,
                btLiveFilter,
                ContextCompat.RECEIVER_EXPORTED
            )
            syncBluetoothStateOnReturn(fromOnStart = true)
            if (AdbRemoteService.isConnected) {
                wifiStatusMessage = AdbRemoteService.currentIp ?: "Connected"
            } else {
                wifiWaitingAuth = false
                wifiStatusMessage = "Tap Search icon to connect"
            }
            refreshAllUi()
        } catch (t: Throwable) {
            showStartupErrorScreen(t)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!uiReady) return
        syncBluetoothStateOnReturn(fromOnStart = false)
        if (AdbRemoteService.isConnected) {
            wifiStatusMessage = AdbRemoteService.currentIp ?: "Connected"
        } else if (!wifiWaitingAuth) {
            wifiStatusMessage = "Tap Search icon to connect"
        }
        refreshAllUi()
    }

    override fun onStop() {
        super.onStop()
        if (!uiReady) return
        AdbRemoteService.stopHoldKey()
        wifiDpad.cancelActiveTouch()
        btDpad.cancelActiveTouch()
        btDpadRepeatTask = null
        stopBackspaceHold()
        btRepeatHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(wifiStatusReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(btStatusReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(btListLiveReceiver)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        dismissBtTvConnectHelpDialog()
        dismissBtPairGuideDialog()
        dismissBtRepairGuideDialog()
        try {
            btUnpairConfirmDialog?.dismiss()
        } catch (_: Exception) {
        }
        btUnpairConfirmDialog = null
        debugLogListener?.let { BtDebugLog.removeListener(it) }
        debugLogListener = null
        try {
            debugLogDialog?.dismiss()
        } catch (_: Exception) {
        }
        debugLogDialog = null
        try {
            btDevicesDialog?.dismiss()
        } catch (_: Exception) {
        }
        btDevicesDialog = null
        btDevicesDialogRefresh = null
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
                return true
            }
        }
        return false
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(packageName) == true
        } catch (_: Exception) {
            true
        }
    }

    private fun promptBatteryOptimizationOnceIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (isIgnoringBatteryOptimizations()) return
        if (prefs.getBoolean("asked_battery_opt_once", false)) return
        prefs.edit().putBoolean("asked_battery_opt_once", true).apply()
        uiHandler.postDelayed({
            if (!isFinishing && !isDestroyed && !isIgnoringBatteryOptimizations()) {
                requestUnrestrictedBatteryPermission()
            }
        }, 900L)
    }

    @SuppressLint("BatteryLife")
    private fun requestUnrestrictedBatteryPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestDirectBluetoothEnable() {
        if (!hasBtConnectPermission()) {
            openBluetoothDialogFlow()
            return
        }
        try {
            btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.rootContainer)

        topStatusDot = findViewById(R.id.topStatusDot)
        tvTopStatusTitle = findViewById(R.id.tvTopStatusTitle)
        tvTopStatusSub = findViewById(R.id.tvTopStatusSub)
        findViewById<View>(R.id.topStatusTextArea).setOnClickListener { v ->
            val now = SystemClock.uptimeMillis()
            if (now - lastStatusTapMs <= 700L) {
                statusTapCount++
            } else {
                statusTapCount = 1
            }
            lastStatusTapMs = now
            if (statusTapCount >= 3) {
                statusTapCount = 0
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                showDebugLogDialog()
            }
        }
        btnTopQuickReconnect = findViewById(R.id.btnTopQuickReconnect)
        btnTopAction = findViewById(R.id.btnTopAction)
        btnTopDisconnect = findViewById(R.id.btnTopDisconnect)

        navTabBar = findViewById(R.id.navTabBar)
        tabRemote = findViewById(R.id.tabRemote)
        tabMouse = findViewById(R.id.tabMouse)
        btnKeyboardToggle = findViewById(R.id.btnKeyboardToggle)
        keyboardDrawer = findViewById(R.id.keyboardDrawer)
        btnLiveTypingToggle = findViewById(R.id.btnLiveTypingToggle)
        etTypeInput = findViewById(R.id.etTypeInput)
        btnSendText = findViewById(R.id.btnSendText)
        btnKeyboardClose = findViewById(R.id.btnKeyboardClose)

        keyboardHiddenRows = listOf<View>(
            findViewById<View>(R.id.wifiRowTop),
            findViewById<View>(R.id.wifiRowVol),
            findViewById<View>(R.id.wifiRowMedia),
            findViewById<View>(R.id.btRowTop),
            findViewById<View>(R.id.btRowVol),
            findViewById<View>(R.id.btRowMedia)
        )

        panelRemote = findViewById(R.id.panelRemote)
        panelMouse = findViewById(R.id.panelMouse)

        wifiDpad = findViewById(R.id.wifiDpad)
        wifiDpad.maxDiameterDp = 232f

        wifiRemoteViews = listOf<View>(
            findViewById<View>(R.id.btnPower),
            findViewById<View>(R.id.btnSettings),
            findViewById<View>(R.id.btnYouTube),
            findViewById<View>(R.id.btnOpenApkManager),
            wifiDpad,
            findViewById<View>(R.id.btnBack),
            findViewById<View>(R.id.btnHome),
            findViewById<View>(R.id.btnApps),
            findViewById<View>(R.id.btnVolDown),
            findViewById<View>(R.id.btnMute),
            findViewById<View>(R.id.btnVolUp),
            findViewById<View>(R.id.btnPrev),
            findViewById<View>(R.id.btnPlayPause),
            findViewById<View>(R.id.btnNext)
        )

        btSpeedRow = findViewById(R.id.btSpeedRow)
        tvBtDpadHint = findViewById(R.id.tvBtDpadHint)
        tvMouseSpeed = findViewById(R.id.tvMouseSpeed)
        seekMouseSpeed = findViewById(R.id.seekMouseSpeed)
        ivBtCenterModeIcon = findViewById(R.id.ivBtCenterModeIcon)
        mouseTouchpadArea = findViewById(R.id.mouseTouchpadArea)
        btDpad = findViewById(R.id.btDpad)
        btDpad.maxDiameterDp = 232f
        btnBtYouTube = findViewById(R.id.btnBtYouTube)

        btnSpeedLock = findViewById(R.id.btnSpeedLock)

        btDimContainers = listOf<View>(
            findViewById<View>(R.id.btRowTop),
            tvBtDpadHint,
            btnSpeedLock,
            findViewById<View>(R.id.btnToggleBtCenterMode),
            findViewById<View>(R.id.btCenterContainer),
            findViewById<View>(R.id.btRowNav),
            findViewById<View>(R.id.btRowVol),
            findViewById<View>(R.id.btRowMedia)
        )

        btControlViews = listOf<View>(
            findViewById<View>(R.id.btnBtPower),
            findViewById<View>(R.id.btnBtSettings),
            btDpad,
            findViewById<View>(R.id.btnBtBack),
            findViewById<View>(R.id.btnBtHome),
            findViewById<View>(R.id.btnBtApps),
            findViewById<View>(R.id.btnBtVolDown),
            findViewById<View>(R.id.btnBtMute),
            findViewById<View>(R.id.btnBtVolUp),
            findViewById<View>(R.id.btnBtPrev),
            findViewById<View>(R.id.btnBtPlayPause),
            findViewById<View>(R.id.btnBtNext),
            btnSpeedLock,
            findViewById<View>(R.id.btnToggleBtCenterMode)
        )

        btnTopAction.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (activeTab == 0) {
                showWifiConnectDialog()
            } else {
                openBluetoothDialogFlow()
            }
        }

        btnTopQuickReconnect.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (activeTab == 0) {
                val lastIp = prefs.getString("last_tv_ip", "").orEmpty()
                if (lastIp.isNotBlank()) AdbRemoteService.connect(this, lastIp)
                else showWifiConnectDialog()
            } else if (BluetoothMouseService.isConnected) {
                showBtRepairGuideDialog(BluetoothMouseService.currentDeviceName, allowWhileConnected = true)
            } else {
                val validLast = getValidLastBondedBtAddress()
                if (!validLast.isNullOrBlank() && hasBtConnectPermission()) {
                    BluetoothMouseService.connect(this, validLast)
                } else {
                    openBluetoothDialogFlow()
                }
            }
        }
        btnTopQuickReconnect.setOnLongClickListener { v ->
            if (activeTab == 1) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                triggerBluetoothHardReset()
                true
            } else {
                false
            }
        }

        btnTopDisconnect.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (activeTab == 0) {
                AdbRemoteService.disconnect(this)
            } else {
                btConnecting = false
                btPairingMode = false
                dismissBtPairGuideDialog()
                dismissBtTvConnectHelpDialog()
                dismissBtRepairGuideDialog()
                BluetoothMouseService.disconnect(this)
            }
        }
        btnTopDisconnect.setOnLongClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            AdbRemoteService.stopAll(this)
            Toast.makeText(this, "Disconnected all", Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun refreshAllUi() {
        updateLiveTopBar()
        applyWifiControlsState()
        applyBluetoothControlsState()
        updateSmartKeyboardAvailability()
    }

    private fun updateLiveTopBar() {
        if (activeTab == 0) {
            btnTopAction.setBackgroundResource(R.drawable.bg_circle_primary)
            btnTopAction.setImageResource(R.drawable.ic_search)
            btnTopAction.contentDescription = "Search TV"

            when {
                AdbRemoteService.isConnected -> {
                    topStatusDot.setBackgroundResource(R.drawable.bg_dot_green)
                    tvTopStatusTitle.text = AdbRemoteService.currentTvName ?: "Connected"
                    tvTopStatusSub.text = AdbRemoteService.currentIp ?: wifiStatusMessage
                    btnTopQuickReconnect.visibility = View.GONE
                    btnTopAction.visibility = View.GONE
                    btnTopDisconnect.visibility = View.VISIBLE
                }

                wifiWaitingAuth -> {
                    topStatusDot.setBackgroundResource(R.drawable.bg_dot_amber)
                    tvTopStatusTitle.text = "Check TV Screen"
                    tvTopStatusSub.text = wifiStatusMessage
                    btnTopQuickReconnect.visibility = View.GONE
                    btnTopAction.visibility = View.GONE
                    btnTopDisconnect.visibility = View.VISIBLE
                }

                else -> {
                    topStatusDot.setBackgroundResource(R.drawable.bg_dot_red)
                    tvTopStatusTitle.text = "Disconnected"
                    tvTopStatusSub.text = wifiStatusMessage
                    val hasLastIp = !prefs.getString("last_tv_ip", "").isNullOrBlank()
                    btnTopQuickReconnect.visibility = if (hasLastIp) View.VISIBLE else View.GONE
                    btnTopAction.visibility = View.VISIBLE
                    btnTopDisconnect.visibility = View.GONE
                }
            }
        } else {
            btnTopAction.setBackgroundResource(R.drawable.bg_circle_bt)
            btnTopAction.setImageResource(R.drawable.ic_bluetooth)
            btnTopAction.contentDescription = "Bluetooth Devices"

            when {
                BluetoothMouseService.isConnected -> {
                    topStatusDot.setBackgroundResource(R.drawable.bg_dot_green)
                    tvTopStatusTitle.text = BluetoothMouseService.currentDeviceName ?: "Bluetooth Connected"
                    tvTopStatusSub.text = btStatusMessage
                    btnTopQuickReconnect.contentDescription = "Fix Connection"
                    btnTopQuickReconnect.visibility = View.VISIBLE
                    btnTopAction.visibility = View.GONE
                    btnTopDisconnect.visibility = View.VISIBLE
                }

                btConnecting || BluetoothMouseService.isConnecting -> {
                    topStatusDot.setBackgroundResource(R.drawable.bg_dot_amber)
                    tvTopStatusTitle.text = BluetoothMouseService.currentDeviceName ?: "Connecting..."
                    tvTopStatusSub.text = btStatusMessage
                    btnTopQuickReconnect.visibility = View.GONE
                    btnTopAction.visibility = View.GONE
                    btnTopDisconnect.visibility = View.VISIBLE
                }

                btPairingMode || BluetoothMouseService.isPairingMode -> {
                    topStatusDot.setBackgroundResource(R.drawable.bg_dot_amber)
                    tvTopStatusTitle.text = "Pairing Ready (Discoverable)"
                    tvTopStatusSub.text = btStatusMessage
                    btnTopQuickReconnect.visibility = View.GONE
                    btnTopAction.visibility = View.GONE
                    btnTopDisconnect.visibility = View.VISIBLE
                }

                else -> {
                    topStatusDot.setBackgroundResource(R.drawable.bg_dot_red)
                    tvTopStatusTitle.text = "Bluetooth"
                    tvTopStatusSub.text = btStatusMessage
                    val hasLastBt = !getValidLastBondedBtAddress().isNullOrBlank()
                    btnTopQuickReconnect.visibility = if (hasLastBt) View.VISIBLE else View.GONE
                    btnTopAction.visibility = View.VISIBLE
                    btnTopDisconnect.visibility = View.GONE
                }
            }
        }
    }

    private fun applyWifiControlsState() {
        val connected = AdbRemoteService.isConnected
        panelRemote.alpha = if (connected) 1.0f else 0.36f
        for (view in wifiRemoteViews) {
            view.isEnabled = connected
            view.isClickable = connected
        }
        if (!connected) {
            wifiDpad.cancelActiveTouch()
            AdbRemoteService.stopHoldKey()
        }
    }

    private fun applyBluetoothControlsState() {
        val btConnected = BluetoothMouseService.isConnected
        val dimAlpha = if (btConnected) 1.0f else 0.36f
        for (container in btDimContainers) {
            container.alpha = dimAlpha
        }
        for (view in btControlViews) {
            view.isEnabled = btConnected
            view.isClickable = btConnected
        }
        if (!btConnected) {
            btDpad.cancelActiveTouch()
            btDpadRepeatTask?.let { btRepeatHandler.removeCallbacks(it) }
            btDpadRepeatTask = null
            isMouseSpeedLocked = true
        }
        applyMouseSpeedLockState()

        val ytReady = btConnected && AdbRemoteService.isConnected
        btnBtYouTube.isEnabled = ytReady
        btnBtYouTube.isClickable = ytReady
        btnBtYouTube.alpha = if (ytReady) 1.0f else 0.32f
    }

    private fun applyMouseSpeedLockState() {
        val btConnected = BluetoothMouseService.isConnected
        val canAdjust = btConnected && !isMouseSpeedLocked
        seekMouseSpeed.isEnabled = canAdjust
        btSpeedRow.alpha = when {
            !btConnected -> 0.36f
            isMouseSpeedLocked -> 0.48f
            else -> 1.0f
        }
        if (isMouseSpeedLocked) {
            btnSpeedLock.setImageResource(R.drawable.ic_lock)
            btnSpeedLock.setBackgroundResource(R.drawable.bg_bt_mode_pill)
            btnSpeedLock.contentDescription = "Unlock Mouse Sensitivity"
        } else {
            btnSpeedLock.setImageResource(R.drawable.ic_lock_open)
            btnSpeedLock.setBackgroundResource(R.drawable.bg_bt_lock_unlocked)
            btnSpeedLock.contentDescription = "Lock Mouse Sensitivity"
        }
    }

    private fun isKeyboardTransportReady(): Boolean {
        return BluetoothMouseService.isConnected || AdbRemoteService.isConnected
    }

    private fun updateSmartKeyboardAvailability() {
        val ready = isKeyboardTransportReady()
        if (!ready) {
            setLiveTypingMode(false)
            if (keyboardDrawerOpen) {
                toggleKeyboardDrawer(false, animate = false)
            }
        }

        btnKeyboardToggle.alpha = when {
            keyboardDrawerOpen -> 1.0f
            ready -> 0.58f
            else -> 0.25f
        }
        btnLiveTypingToggle.isEnabled = ready
        etTypeInput.isEnabled = ready
        btnSendText.isEnabled = ready
        updateKeyboardHint()
    }

    private fun updateKeyboardHint() {
        val usingBt = BluetoothMouseService.isConnected
        etTypeInput.hint = when {
            usingBt && liveTypingEnabled -> "Live typing (BT)..."
            usingBt -> "Type for TV (BT)..."
            liveTypingEnabled -> "Live typing (Wi-Fi)..."
            else -> "Type for TV..."
        }
    }

    private fun setupTabsAndKeyboardDrawer() {
        val selectTab: (Int) -> Unit = { idx ->
            activeTab = idx
            wifiDpad.cancelActiveTouch()
            btDpad.cancelActiveTouch()
            btDpadRepeatTask = null
            AdbRemoteService.stopHoldKey()
            btRepeatHandler.removeCallbacksAndMessages(null)
            panelRemote.visibility = if (idx == 0) View.VISIBLE else View.GONE
            panelMouse.visibility = if (idx == 1) View.VISIBLE else View.GONE

            if (idx == 0) {
                tabRemote.setBackgroundResource(R.drawable.bg_tab_active)
                tabRemote.alpha = 1.0f
                tabMouse.setBackgroundResource(R.drawable.bg_tab_inactive)
                tabMouse.alpha = 0.52f
            } else {
                tabRemote.setBackgroundResource(R.drawable.bg_tab_inactive)
                tabRemote.alpha = 0.52f
                tabMouse.setBackgroundResource(R.drawable.bg_tab_bt_active)
                tabMouse.alpha = 1.0f
                prepareBluetoothSilentlyIfAllowed()
            }
            updateLiveTopBar()
        }

        tabRemote.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            selectTab(0)
            if (!AdbRemoteService.isConnected) {
                showWifiSetupInfoDialog()
            }
        }
        tabMouse.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            selectTab(1)
        }
        selectTab(1)

        btnKeyboardToggle.setOnClickListener { v ->
            if (!isKeyboardTransportReady()) {
                Toast.makeText(this, "Connect Wi-Fi or Bluetooth first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            toggleKeyboardDrawer(true, animate = true)
        }

        btnKeyboardClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            toggleKeyboardDrawer(false, animate = true)
        }
    }

    private fun toggleKeyboardDrawer(open: Boolean, animate: Boolean) {
        keyboardDrawerOpen = open
        navTabBar.animate().cancel()
        keyboardDrawer.animate().cancel()

        // While typing, tuck non-essential Power/Vol/Media rows away so Touchpad & Nav stay spacious & usable!
        val rowVisibility = if (open) View.GONE else View.VISIBLE
        for (row in keyboardHiddenRows) {
            row.visibility = rowVisibility
        }

        val slidePx = 22f * resources.displayMetrics.density
        val easeOut = DecelerateInterpolator(1.6f)

        if (open) {
            updateKeyboardHint()
            if (animate) {
                navTabBar.animate()
                    .alpha(0f)
                    .translationX(-slidePx)
                    .setDuration(140L)
                    .setInterpolator(easeOut)
                    .withEndAction {
                        if (keyboardDrawerOpen) {
                            navTabBar.visibility = View.GONE
                            navTabBar.alpha = 1f
                            navTabBar.translationX = 0f
                        }
                    }
                    .start()

                keyboardDrawer.alpha = 0f
                keyboardDrawer.translationX = slidePx
                keyboardDrawer.visibility = View.VISIBLE
                keyboardDrawer.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(200L)
                    .setInterpolator(easeOut)
                    .start()
            } else {
                navTabBar.visibility = View.GONE
                navTabBar.alpha = 1f
                navTabBar.translationX = 0f
                keyboardDrawer.visibility = View.VISIBLE
                keyboardDrawer.alpha = 1f
                keyboardDrawer.translationX = 0f
            }

            etTypeInput.requestFocus()
            uiHandler.postDelayed({
                if (keyboardDrawerOpen) {
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(etTypeInput, InputMethodManager.SHOW_IMPLICIT)
                }
            }, 90L)
        } else {
            stopBackspaceHold()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(etTypeInput.windowToken, 0)
            etTypeInput.clearFocus()

            if (animate) {
                keyboardDrawer.animate()
                    .alpha(0f)
                    .translationX(slidePx)
                    .setDuration(140L)
                    .setInterpolator(easeOut)
                    .withEndAction {
                        if (!keyboardDrawerOpen) {
                            keyboardDrawer.visibility = View.GONE
                            keyboardDrawer.alpha = 1f
                            keyboardDrawer.translationX = 0f
                        }
                    }
                    .start()

                navTabBar.alpha = 0f
                navTabBar.translationX = -slidePx
                navTabBar.visibility = View.VISIBLE
                navTabBar.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(200L)
                    .setInterpolator(easeOut)
                    .start()
            } else {
                keyboardDrawer.visibility = View.GONE
                keyboardDrawer.alpha = 1f
                keyboardDrawer.translationX = 0f
                navTabBar.visibility = View.VISIBLE
                navTabBar.alpha = 1f
                navTabBar.translationX = 0f
            }

            btnKeyboardToggle.alpha = if (isKeyboardTransportReady()) 0.58f else 0.25f
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindHoldKey(viewId: Int, keyCode: Int) {
        findViewById<View>(viewId).setOnTouchListener { v, event ->
            if (!AdbRemoteService.isConnected) {
                v.isPressed = false
                return@setOnTouchListener false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    AdbRemoteService.startHoldKey(keyCode)
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    AdbRemoteService.stopHoldKey()
                    true
                }

                else -> false
            }
        }
    }

    private fun bindTapKey(viewId: Int, keyCode: Int) {
        findViewById<View>(viewId).setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            AdbRemoteService.sendKeyEvent(keyCode)
        }
    }

    private fun setupRemoteButtons() {
        wifiDpad.onDirectionDown = { zone ->
            if (AdbRemoteService.isConnected) {
                val key = when (zone) {
                    ProDpadView.Zone.UP -> KEY_DPAD_UP
                    ProDpadView.Zone.DOWN -> KEY_DPAD_DOWN
                    ProDpadView.Zone.LEFT -> KEY_DPAD_LEFT
                    ProDpadView.Zone.RIGHT -> KEY_DPAD_RIGHT
                    else -> -1
                }
                if (key > 0) AdbRemoteService.startHoldKey(key)
            }
        }
        wifiDpad.onDirectionUp = {
            AdbRemoteService.stopHoldKey()
        }
        wifiDpad.onCenterClick = {
            if (AdbRemoteService.isConnected) {
                AdbRemoteService.sendKeyEvent(KEY_DPAD_CENTER)
            }
        }

        bindHoldKey(R.id.btnVolUp, KEY_VOL_UP)
        bindHoldKey(R.id.btnVolDown, KEY_VOL_DOWN)
        bindTapKey(R.id.btnBack, KEY_BACK)
        bindTapKey(R.id.btnHome, KEY_HOME)
        bindTapKey(R.id.btnMute, KEY_MUTE)
        bindTapKey(R.id.btnPlayPause, KEY_MEDIA_PLAY_PAUSE)
        bindTapKey(R.id.btnPrev, KEY_MEDIA_PREV)
        bindTapKey(R.id.btnNext, KEY_MEDIA_NEXT)

        val btnPower = findViewById<ImageButton>(R.id.btnPower)
        btnPower.setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnClickListener
            if (AdbRemoteService.sendPowerKey()) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                btnPower.alpha = 0.42f
                uiHandler.postDelayed({ btnPower.alpha = 1.0f }, 2500L)
            }
        }

        val btnSettings = findViewById<ImageButton>(R.id.btnSettings)
        btnSettings.setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            AdbRemoteService.openTvSettings()
        }
        btnSettings.setOnLongClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnLongClickListener true
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            AdbRemoteService.openWifiSettings()
            true
        }

        val btnApps = findViewById<ImageButton>(R.id.btnApps)
        btnApps.setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            AdbRemoteService.openTvApps()
        }
        btnApps.setOnLongClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnLongClickListener true
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            AdbRemoteService.openInstalledAppsSettings()
            true
        }

        findViewById<View>(R.id.btnYouTube).setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            AdbRemoteService.launchYouTube()
        }

        findViewById<View>(R.id.btnOpenApkManager).setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            startActivity(Intent(this, TvAppsActivity::class.java))
        }
    }

    private fun dispatchSmartText(text: String) {
        if (text.isEmpty()) return
        if (BluetoothMouseService.isConnected) {
            BluetoothMouseService.sendText(text)
        } else if (AdbRemoteService.isConnected) {
            AdbRemoteService.sendText(text)
        }
    }

    private fun dispatchSmartBackspace() {
        if (BluetoothMouseService.isConnected) {
            BluetoothMouseService.sendRemoteKey("BACKSPACE")
        } else if (AdbRemoteService.isConnected) {
            AdbRemoteService.sendKeyEvent(KEY_DEL)
        }
    }

    private fun dispatchSmartEnter() {
        if (BluetoothMouseService.isConnected) {
            BluetoothMouseService.sendRemoteKey("ENTER")
        } else if (AdbRemoteService.isConnected) {
            AdbRemoteService.sendKeyEvent(KEY_ENTER)
        }
    }

    private fun stopBackspaceHold() {
        backspaceRepeatTask?.let { uiHandler.removeCallbacks(it) }
        backspaceRepeatTask = null
        if (uiReady) {
            btnSendText.isPressed = false
        }
    }

    private fun setLiveTypingMode(enabled: Boolean) {
        stopBackspaceHold()
        liveTypingEnabled = enabled
        etTypeInput.liveMode = enabled

        if (enabled) {
            btnLiveTypingToggle.setBackgroundResource(R.drawable.bg_live_on)
            btnLiveTypingToggle.setTextColor(ContextCompat.getColor(this, R.color.status_green))
            btnSendText.setImageResource(R.drawable.ic_backspace)
            btnSendText.setBackgroundResource(R.drawable.bg_circle_btn)
            btnSendText.contentDescription = "Backspace"
            etTypeInput.setText("")
            etTypeInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else {
            btnLiveTypingToggle.setBackgroundResource(R.drawable.bg_live_off)
            btnLiveTypingToggle.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            btnSendText.setImageResource(R.drawable.ic_send)
            btnSendText.setBackgroundResource(R.drawable.bg_circle_primary)
            btnSendText.contentDescription = "Send"
            etTypeInput.inputType = InputType.TYPE_CLASS_TEXT
        }
        updateKeyboardHint()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupKeyboardBarActions() {
        btnLiveTypingToggle.setOnClickListener { v ->
            if (!isKeyboardTransportReady()) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            setLiveTypingMode(!liveTypingEnabled)
            etTypeInput.requestFocus()
        }

        etTypeInput.onLiveText = { text -> dispatchSmartText(text) }
        etTypeInput.onLiveBackspace = { dispatchSmartBackspace() }
        etTypeInput.onLiveEnter = { dispatchSmartEnter() }

        // Smart Swap: In Live Mode, this button becomes Backspace with Hold-to-Delete (never dismisses keyboard!)
        btnSendText.setOnTouchListener { v, event ->
            if (!liveTypingEnabled) {
                return@setOnTouchListener false
            }
            if (!isKeyboardTransportReady()) {
                stopBackspaceHold()
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    dispatchSmartBackspace()
                    stopBackspaceHold()
                    v.isPressed = true
                    val task = object : Runnable {
                        override fun run() {
                            if (v.isPressed && liveTypingEnabled && isKeyboardTransportReady()) {
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                dispatchSmartBackspace()
                                uiHandler.postDelayed(this, 95L)
                            } else {
                                stopBackspaceHold()
                            }
                        }
                    }
                    backspaceRepeatTask = task
                    uiHandler.postDelayed(task, 380L)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (event.x < 0f || event.x > v.width || event.y < 0f || event.y > v.height) {
                        stopBackspaceHold()
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopBackspaceHold()
                    true
                }

                else -> true
            }
        }

        btnSendText.setOnClickListener { v ->
            if (liveTypingEnabled || !isKeyboardTransportReady()) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val txt = etTypeInput.text?.toString().orEmpty()
            if (txt.isNotEmpty()) {
                dispatchSmartText(txt)
                etTypeInput.setText("")
            } else {
                dispatchSmartEnter()
            }
        }

        etTypeInput.setOnEditorActionListener { _, actionId, _ ->
            if (!isKeyboardTransportReady()) return@setOnEditorActionListener true
            if (actionId == EditorInfo.IME_ACTION_SEND ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE
            ) {
                if (liveTypingEnabled) {
                    dispatchSmartEnter()
                } else {
                    val txt = etTypeInput.text?.toString().orEmpty()
                    if (txt.isNotEmpty()) {
                        dispatchSmartText(txt)
                        etTypeInput.setText("")
                    }
                    dispatchSmartEnter()
                }
                true
            } else {
                false
            }
        }
    }

    private fun hasBtConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun hasBtAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun prepareBluetoothSilentlyIfAllowed() {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
            if (!hasBtConnectPermission()) return
            val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (btAdapter?.isEnabled == true) {
                BluetoothMouseService.prepare(this)
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun startDiscoverableTvPairingMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Toast.makeText(this, "Bluetooth HID requires Android 9+", Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasBtConnectPermission() || !hasBtAdvertisePermission()) {
            pendingDiscoverableAfterPerm = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE),
                    203
                )
            }
            return
        }

        // Ask Android Discoverable permission FIRST (Zero overlap!) -> Start HID + show Pair Guide only after Allow!
        try {
            val discoverIntent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            }
            discoverableLauncher.launch(discoverIntent)
        } catch (_: Exception) {
            BluetoothMouseService.startPairingMode(this)
            showBtPairGuideDialog()
        }
    }

    private fun openBluetoothDialogFlow() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Toast.makeText(this, "Bluetooth HID requires Android 9+", Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasBtConnectPermission()) {
            pendingBtDialogAfterPerm = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE),
                    202
                )
            }
            return
        }
        prepareBluetoothSilentlyIfAllowed()
        showBluetoothConnectDialog()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            promptBatteryOptimizationOnceIfNeeded()
        } else if (requestCode == 202 && pendingBtDialogAfterPerm) {
            pendingBtDialogAfterPerm = false
            if (hasBtConnectPermission()) {
                prepareBluetoothSilentlyIfAllowed()
                showBluetoothConnectDialog()
            } else {
                Toast.makeText(this, "Bluetooth permission needed", Toast.LENGTH_SHORT).show()
            }
        } else if (requestCode == 203 && pendingDiscoverableAfterPerm) {
            pendingDiscoverableAfterPerm = false
            if (hasBtConnectPermission() && hasBtAdvertisePermission()) {
                startDiscoverableTvPairingMode()
            } else {
                Toast.makeText(this, "Bluetooth permissions needed for TV pairing", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerBluetoothHardReset() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Toast.makeText(this, "Bluetooth HID requires Android 9+", Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasBtConnectPermission()) {
            openBluetoothDialogFlow()
            return
        }
        val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            Toast.makeText(this, "Turn ON Bluetooth first", Toast.LENGTH_SHORT).show()
            return
        }
        val validLast = getValidLastBondedBtAddress()
        Toast.makeText(this, "Resetting Bluetooth HID...", Toast.LENGTH_SHORT).show()
        BluetoothMouseService.hardReset(this, validLast)
    }

    /**
     * Returns saved last_bt_addr ONLY if Bluetooth is ON and that device is STILL paired!
     * Auto-removes stale/unpaired ghost addresses so ↻ never reconnects to an unpaired gadget.
     */
    @SuppressLint("MissingPermission")
    private fun getValidLastBondedBtAddress(): String? {
        val saved = prefs.getString("last_bt_addr", "").orEmpty().trim()
        if (saved.isEmpty()) return null
        if (!hasBtConnectPermission()) return saved
        val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return null
        if (!btAdapter.isEnabled) return null
        val bonded = try {
            btAdapter.bondedDevices
        } catch (_: Exception) {
            null
        } ?: return null
        val stillBonded = bonded.any { it.address.equals(saved, ignoreCase = true) }
        if (!stillBonded) {
            prefs.edit().remove("last_bt_addr").apply()
            BtDebugLog.log("UI", "Auto-cleared stale unpaired last_bt_addr ($saved)")
            return null
        }
        return saved
    }

    /**
     * Bulletproof sync whenever returning from Phone Bluetooth Settings or background:
     * - Re-validates paired devices & clears stale ghost addresses
     * - Auto-rearms Pairing Mode + HID if user toggled BT while Pair Guide was open
     * - Dismisses stale Connect-from-TV popup if user already unpaired the TV
     * - Live-refreshes all open Bluetooth dialogs
     */
    @SuppressLint("MissingPermission")
    private fun syncBluetoothStateOnReturn(fromOnStart: Boolean) {
        val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val btEnabled = try { btAdapter?.isEnabled == true } catch (_: Exception) { false }

        val validLast = getValidLastBondedBtAddress()
        val hasAnyBonded = try {
            btEnabled && hasBtConnectPermission() && (btAdapter?.bondedDevices?.isNotEmpty() == true)
        } catch (_: Exception) {
            false
        }

        btConnecting = BluetoothMouseService.isConnecting
        btPairingMode = BluetoothMouseService.isPairingMode

        if (!btEnabled) {
            btConnecting = false
            btStatusMessage = "Turn ON Bluetooth first"
            dismissBtTvConnectHelpDialog()
            if (btDevicesDialog?.isShowing == true) btDevicesDialogRefresh?.invoke()
            if (btPairGuideDialog?.isShowing == true) btPairGuideStatusRefresh?.invoke()
            return
        }

        if (BluetoothMouseService.isConnected) {
            btStatusMessage = "Connected • Mouse & Remote"
            dismissBtTvConnectHelpDialog()
            dismissBtPairGuideDialog()
            dismissBtRepairGuideDialog()
        } else {
            // If user returned from Settings while Pair New TV dialog is still open, ensure Pairing Mode + HID stay armed!
            if (btPairGuideDialog?.isShowing == true) {
                if (!BluetoothMouseService.isPairingMode && !BluetoothMouseService.isConnecting && hasBtConnectPermission()) {
                    BtDebugLog.log("UI", "Re-arming Pairing Mode cleanly on return from Settings")
                    BluetoothMouseService.startPairingMode(this)
                    btPairingMode = true
                }
                btStatusMessage = "Pair phone from TV Bluetooth Settings"
            } else if (BluetoothMouseService.isPairingMode) {
                btStatusMessage = "Pair phone from TV Bluetooth Settings"
            } else if (BluetoothMouseService.pendingSuggestRepair) {
                showBtRepairGuideDialog(BluetoothMouseService.currentDeviceName)
            } else if (BluetoothMouseService.pendingSuggestTvConnect) {
                if (!hasAnyBonded) {
                    // User already unpaired the TV in Settings — don't keep showing stale Connect-from-TV popup!
                    dismissBtTvConnectHelpDialog()
                    BluetoothMouseService.clearTvConnectWait(this)
                    btStatusMessage = "Tap Bluetooth icon to pair TV"
                } else {
                    showBtTvConnectHelpDialog()
                }
            } else {
                btStatusMessage = if (!hasAnyBonded) {
                    "No paired TV • Tap Bluetooth icon"
                } else {
                    BluetoothMouseService.lastStatusMessage.ifBlank { "Tap Bluetooth icon to connect" }
                }
                if (fromOnStart || !BluetoothMouseService.isHidRegistered) {
                    prepareBluetoothSilentlyIfAllowed()
                }
            }
        }

        if (btDevicesDialog?.isShowing == true) {
            btDevicesDialogRefresh?.invoke()
        }
        if (btPairGuideDialog?.isShowing == true) {
            btPairGuideStatusRefresh?.invoke()
        }
        if (validLast == null && btStatusMessage.contains("Tap ↻", ignoreCase = true) && !hasAnyBonded) {
            btStatusMessage = "No paired TV • Tap Bluetooth icon"
        }
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothConnectDialog() {
        try {
            btDevicesDialog?.dismiss()
        } catch (_: Exception) {
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_connect_bt, null)
        val listContainer = view.findViewById<LinearLayout>(R.id.btDialogListContainer)
        val tvHint = view.findViewById<TextView>(R.id.tvBtDialogHint)
        val btnClose = view.findViewById<ImageButton>(R.id.btnBtDialogClose)
        val btnPairNewTv = view.findViewById<Button>(R.id.btnBtDialogPairNewTv)
        val btnSettings = view.findViewById<Button>(R.id.btnBtDialogSettings)
        val btnBatteryKeepAlive = view.findViewById<Button>(R.id.btnBtDialogBatteryKeepAlive)
        btnBatteryKeepAlive.visibility = if (isIgnoringBatteryOptimizations()) View.GONE else View.VISIBLE

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }

        val populate = {
            listContainer.removeAllViews()
            btnBatteryKeepAlive.visibility = if (isIgnoringBatteryOptimizations()) View.GONE else View.VISIBLE
            val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            when {
                btAdapter == null -> {
                    tvHint.text = "Bluetooth not supported on this phone."
                    btnPairNewTv.visibility = View.GONE
                }

                !btAdapter.isEnabled -> {
                    tvHint.text = "Bluetooth is OFF. Turn ON Bluetooth to connect."
                    btnPairNewTv.visibility = View.VISIBLE
                    btnPairNewTv.text = "Turn ON Bluetooth"
                }

                else -> {
                    btnPairNewTv.visibility = View.VISIBLE
                    btnPairNewTv.text = "Pair New TV"
                    val lastAddr = getValidLastBondedBtAddress().orEmpty()
                    val bonded = btAdapter.bondedDevices?.toList().orEmpty()
                        .sortedByDescending { it.address == lastAddr }

                    if (bonded.isEmpty()) {
                        tvHint.text = "No paired TV yet. Tap Pair New TV below."
                    } else {
                        tvHint.text = "Tap a TV to connect • Trash icon to unpair"
                        bonded.forEach { dev ->
                            val itemView = LayoutInflater.from(this)
                                .inflate(R.layout.item_bt_device, listContainer, false)
                            val tvName = itemView.findViewById<TextView>(R.id.tvBtItemName)
                            val tvSub = itemView.findViewById<TextView>(R.id.tvBtItemSub)
                            val activeDot = itemView.findViewById<View>(R.id.btItemActiveDot)
                            val btnUnpair = itemView.findViewById<ImageButton>(R.id.btnBtItemUnpair)

                            val name = dev.name ?: dev.address
                            val isLast = dev.address == lastAddr
                            val isActive = BluetoothMouseService.isConnected &&
                                (BluetoothMouseService.currentDeviceAddress == dev.address ||
                                    BluetoothMouseService.currentDeviceName == name)

                            tvName.text = name
                            tvSub.text = when {
                                isActive -> "Connected"
                                isLast -> "Last connected"
                                else -> "Paired device"
                            }
                            activeDot.visibility = if (isActive) View.VISIBLE else View.GONE

                            itemView.setOnClickListener { v ->
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                prefs.edit().putString("last_bt_addr", dev.address).apply()
                                BluetoothMouseService.connect(this@PhoneRemoteActivity, dev.address)
                                dialog.dismiss()
                            }

                            btnUnpair.setOnClickListener { v ->
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                showBtUnpairConfirmDialog(dev, name)
                            }
                            listContainer.addView(itemView)
                        }
                    }
                }
            }
        }

        btnPairNewTv.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (btAdapter != null && !btAdapter.isEnabled) {
                // Direct in-app Bluetooth ON (NO 300s Pairing Mode / NO HID reset!)
                requestDirectBluetoothEnable()
            } else {
                dialog.dismiss()
                startDiscoverableTvPairingMode()
            }
        }

        btnSettings.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (btAdapter?.isEnabled == true && hasBtConnectPermission()) {
                BluetoothMouseService.prepare(this)
            }
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }

        btnBatteryKeepAlive.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            requestUnrestrictedBatteryPermission()
        }

        btDevicesDialog = dialog
        btDevicesDialogRefresh = populate
        dialog.setOnDismissListener {
            if (btDevicesDialog === dialog) {
                btDevicesDialog = null
                btDevicesDialogRefresh = null
            }
        }

        dialog.show()
        populate()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindBtHoldKey(viewId: Int, btKey: String, intervalMs: Long = 115L) {
        val view = findViewById<View>(viewId)
        var repeatTask: Runnable? = null

        view.setOnTouchListener { v, event ->
            if (!BluetoothMouseService.isConnected) {
                v.isPressed = false
                return@setOnTouchListener false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    BluetoothMouseService.sendRemoteKey(btKey)

                    val task = object : Runnable {
                        override fun run() {
                            if (v.isPressed && BluetoothMouseService.isConnected) {
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                BluetoothMouseService.sendRemoteKey(btKey)
                                btRepeatHandler.postDelayed(this, intervalMs)
                            }
                        }
                    }
                    repeatTask = task
                    btRepeatHandler.postDelayed(task, 320L)
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    repeatTask?.let { btRepeatHandler.removeCallbacks(it) }
                    repeatTask = null
                    true
                }

                else -> false
            }
        }
    }

    private fun bindBtTapKey(viewId: Int, btKey: String) {
        findViewById<View>(viewId).setOnClickListener { v ->
            if (!BluetoothMouseService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            BluetoothMouseService.sendRemoteKey(btKey)
        }
    }

    private fun applyBtCenterMode(showDpad: Boolean) {
        btCenterIsDpad = showDpad
        btDpad.cancelActiveTouch()
        btDpadRepeatTask = null
        btRepeatHandler.removeCallbacksAndMessages(null)
        if (showDpad) {
            mouseTouchpadArea.visibility = View.GONE
            btDpad.visibility = View.VISIBLE
            btSpeedRow.visibility = View.GONE
            btnSpeedLock.visibility = View.GONE
            tvBtDpadHint.visibility = View.VISIBLE
            ivBtCenterModeIcon.setImageResource(R.drawable.ic_tab_mouse)
            ivBtCenterModeIcon.contentDescription = "Switch to Mouse"
        } else {
            btDpad.visibility = View.GONE
            mouseTouchpadArea.visibility = View.VISIBLE
            tvBtDpadHint.visibility = View.GONE
            btSpeedRow.visibility = View.VISIBLE
            btnSpeedLock.visibility = View.VISIBLE
            ivBtCenterModeIcon.setImageResource(R.drawable.ic_tab_remote)
            ivBtCenterModeIcon.contentDescription = "Switch to D-Pad"
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBluetoothTab() {
        btnSpeedLock.setOnClickListener { v ->
            if (!BluetoothMouseService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            isMouseSpeedLocked = !isMouseSpeedLocked
            applyMouseSpeedLockState()
        }

        findViewById<View>(R.id.btnToggleBtCenterMode).setOnClickListener { v ->
            if (!BluetoothMouseService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            applyBtCenterMode(!btCenterIsDpad)
        }
        applyBtCenterMode(true)

        val savedProgress = prefs.getInt("bt_mouse_speed", 11).coerceIn(0, 30)
        seekMouseSpeed.progress = savedProgress
        mouseSensitivity = 0.5f + (savedProgress * 0.1f)
        tvMouseSpeed.text = String.format(Locale.US, "%.1fx", mouseSensitivity)

        // Block accidental slider drags whenever sensitivity is locked!
        seekMouseSpeed.setOnTouchListener { _, _ ->
            !BluetoothMouseService.isConnected || isMouseSpeedLocked
        }

        seekMouseSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && isMouseSpeedLocked) return
                mouseSensitivity = 0.5f + (progress * 0.1f)
                tvMouseSpeed.text = String.format(Locale.US, "%.1fx", mouseSensitivity)
                if (fromUser) prefs.edit().putInt("bt_mouse_speed", progress).apply()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        applyMouseSpeedLockState()

        val btnBtPower = findViewById<ImageButton>(R.id.btnBtPower)
        btnBtPower.setOnClickListener { v ->
            if (!BluetoothMouseService.isConnected) return@setOnClickListener
            if (BluetoothMouseService.sendPowerKey()) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                btnBtPower.alpha = 0.42f
                uiHandler.postDelayed({ btnBtPower.alpha = 1.0f }, 2500L)
            }
        }

        val btnBtSettings = findViewById<ImageButton>(R.id.btnBtSettings)
        btnBtSettings.setOnClickListener { v ->
            if (!BluetoothMouseService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            // Always send Bluetooth Quick Settings (Meta + N) cleanly — never conflicts with Wi-Fi!
            BluetoothMouseService.sendRemoteKey("QUICK_SETTINGS")
        }

        btnBtYouTube.setOnClickListener { v ->
            if (!BluetoothMouseService.isConnected || !AdbRemoteService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            AdbRemoteService.launchYouTube()
        }

        btDpad.onDirectionDown = { zone ->
            if (BluetoothMouseService.isConnected) {
                val btKey = when (zone) {
                    ProDpadView.Zone.UP -> "UP"
                    ProDpadView.Zone.DOWN -> "DOWN"
                    ProDpadView.Zone.LEFT -> "LEFT"
                    ProDpadView.Zone.RIGHT -> "RIGHT"
                    else -> null
                }
                if (btKey != null) {
                    btDpadRepeatTask?.let { btRepeatHandler.removeCallbacks(it) }
                    BluetoothMouseService.sendRemoteKey(btKey)
                    val task = object : Runnable {
                        override fun run() {
                            if (BluetoothMouseService.isConnected) {
                                btDpad.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                BluetoothMouseService.sendRemoteKey(btKey)
                                btRepeatHandler.postDelayed(this, 115L)
                            }
                        }
                    }
                    btDpadRepeatTask = task
                    btRepeatHandler.postDelayed(task, 320L)
                }
            }
        }
        btDpad.onDirectionUp = {
            btDpadRepeatTask?.let { btRepeatHandler.removeCallbacks(it) }
            btDpadRepeatTask = null
        }
        btDpad.onCenterClick = {
            if (BluetoothMouseService.isConnected) {
                BluetoothMouseService.sendRemoteKey("OK")
            }
        }

        bindBtTapKey(R.id.btnBtBack, "BACK")
        bindBtTapKey(R.id.btnBtHome, "HOME")
        val btnBtApps = findViewById<ImageButton>(R.id.btnBtApps)
        btnBtApps.setOnClickListener { v ->
            if (!BluetoothMouseService.isConnected) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (AdbRemoteService.isConnected) {
                AdbRemoteService.openTvApps()
            } else {
                BluetoothMouseService.sendRemoteKey("APPS")
            }
        }
        btnBtApps.setOnLongClickListener { v ->
            if (AdbRemoteService.isConnected) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                AdbRemoteService.openInstalledAppsSettings()
            }
            true
        }

        bindBtHoldKey(R.id.btnBtVolDown, "VOL_DOWN", 110L)
        bindBtTapKey(R.id.btnBtMute, "MUTE")
        bindBtHoldKey(R.id.btnBtVolUp, "VOL_UP", 110L)

        bindBtTapKey(R.id.btnBtPrev, "PREV")
        bindBtTapKey(R.id.btnBtPlayPause, "PLAY_PAUSE")
        bindBtTapKey(R.id.btnBtNext, "NEXT")

        var lastX = 0f
        var lastY = 0f
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        var movedDistance = 0f

        var isTwoFinger = false
        var twoFingerStart = 0L
        var lastTwoAvgY = 0f
        var twoScrollAccum = 0f
        var twoTotalMove = 0f
        var twoTapDone = false

        val flushMouseFrame = object : Runnable {
            override fun run() {
                mouseFlushScheduled = false
                if (!BluetoothMouseService.isConnected) {
                    mouseAccumX = 0f
                    mouseAccumY = 0f
                    return
                }
                val ix = mouseAccumX.roundToInt().coerceIn(-127, 127)
                val iy = mouseAccumY.roundToInt().coerceIn(-127, 127)
                if (ix != 0 || iy != 0) {
                    mouseAccumX -= ix
                    mouseAccumY -= iy
                    BluetoothMouseService.sendMouseMove(ix, iy, 0)
                }
            }
        }

        mouseTouchpadArea.setOnTouchListener { v, event ->
            if (!BluetoothMouseService.isConnected) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.setBackgroundResource(R.drawable.bg_touchpad_active)
                    lastX = event.x
                    lastY = event.y
                    downX = event.x
                    downY = event.y
                    downTime = System.currentTimeMillis()
                    movedDistance = 0f
                    mouseAccumX = 0f
                    mouseAccumY = 0f
                    isTwoFinger = false
                    twoTapDone = false
                    true
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        isTwoFinger = true
                        twoFingerStart = System.currentTimeMillis()
                        lastTwoAvgY = (event.getY(0) + event.getY(1)) / 2f
                        twoScrollAccum = 0f
                        twoTotalMove = 0f
                        twoTapDone = false
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (isTwoFinger && event.pointerCount >= 2) {
                        val avgY = (event.getY(0) + event.getY(1)) / 2f
                        val dy = avgY - lastTwoAvgY
                        lastTwoAvgY = avgY
                        twoTotalMove += abs(dy)
                        twoScrollAccum += dy

                        val threshold = 18f
                        if (abs(twoScrollAccum) >= threshold) {
                            val steps = (twoScrollAccum / threshold).toInt()
                            twoScrollAccum -= steps * threshold
                            val wheel = steps.coerceIn(-5, 5)
                            if (wheel != 0) {
                                BluetoothMouseService.sendMouseMove(0, 0, wheel = wheel)
                            }
                        }
                    } else if (!isTwoFinger && event.pointerCount == 1) {
                        val rawDx = event.x - lastX
                        val rawDy = event.y - lastY
                        lastX = event.x
                        lastY = event.y

                        // Smart Velocity Acceleration: slow finger = pinpoint accuracy, fast flick = cross screen!
                        val speed = hypot(rawDx.toDouble(), rawDy.toDouble()).toFloat()
                        val accel = when {
                            speed < 5f -> 1.0f
                            speed < 18f -> 1.0f + ((speed - 5f) / 13f) * 0.55f
                            else -> (1.55f + ((speed - 18f) / 28f) * 0.65f).coerceAtMost(2.2f)
                        }

                        val dx = rawDx * mouseSensitivity * accel
                        val dy = rawDy * mouseSensitivity * accel
                        movedDistance += abs(dx) + abs(dy)

                        // 60Hz Frame Batching (16ms) prevents 120Hz touch flooding -> silky smooth cursor!
                        mouseAccumX += dx
                        mouseAccumY += dy
                        if (!mouseFlushScheduled) {
                            mouseFlushScheduled = true
                            mouseFlushHandler.postDelayed(flushMouseFrame, 16L)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_POINTER_UP -> {
                    if (isTwoFinger && !twoTapDone) {
                        val elapsed = System.currentTimeMillis() - twoFingerStart
                        if (elapsed < 280L && twoTotalMove < 26f) {
                            twoTapDone = true
                            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            BluetoothMouseService.sendRemoteKey("BACK")
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.setBackgroundResource(R.drawable.bg_touchpad)
                    mouseFlushHandler.removeCallbacks(flushMouseFrame)
                    flushMouseFrame.run()
                    if (!isTwoFinger) {
                        val elapsed = System.currentTimeMillis() - downTime
                        val dist = abs(event.x - downX) + abs(event.y - downY)
                        if (elapsed < 260L && dist < 22f && movedDistance < 35f) {
                            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            BluetoothMouseService.sendLeftClick()
                        }
                    }
                    isTwoFinger = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.setBackgroundResource(R.drawable.bg_touchpad)
                    mouseFlushHandler.removeCallbacks(flushMouseFrame)
                    mouseFlushScheduled = false
                    mouseAccumX = 0f
                    mouseAccumY = 0f
                    isTwoFinger = false
                    true
                }

                else -> false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun getPhoneBluetoothDisplayName(): String {
        val btName = try {
            if (hasBtConnectPermission()) {
                (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.name
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
        if (!btName.isNullOrBlank()) return btName
        return Build.MODEL?.takeIf { it.isNotBlank() } ?: "this phone"
    }

    private fun dismissBtPairGuideDialog() {
        try {
            btPairGuideDialog?.let { dlg ->
                if (dlg.isShowing) dlg.dismiss()
            }
        } catch (_: Exception) {
        }
        btPairGuideDialog = null
    }

    @SuppressLint("MissingPermission")
    private fun showBtUnpairConfirmDialog(device: BluetoothDevice, displayName: String) {
        try {
            btUnpairConfirmDialog?.dismiss()
        } catch (_: Exception) {
        }
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_bt_unpair_confirm, null)
        val tvTitle = view.findViewById<TextView>(R.id.tvUnpairTitle)
        val btnCancel = view.findViewById<Button>(R.id.btnUnpairCancel)
        val btnConfirm = view.findViewById<Button>(R.id.btnUnpairConfirm)

        tvTitle.text = "Unpair '$displayName'?"

        val confirmDlg = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        confirmDlg.setCanceledOnTouchOutside(false)
        confirmDlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnCancel.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            confirmDlg.dismiss()
        }

        btnConfirm.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            confirmDlg.dismiss()
            performInAppUnpair(device, displayName)
        }

        confirmDlg.setOnDismissListener {
            if (btUnpairConfirmDialog === confirmDlg) {
                btUnpairConfirmDialog = null
            }
        }

        btUnpairConfirmDialog = confirmDlg
        try {
            confirmDlg.show()
        } catch (_: Exception) {
            btUnpairConfirmDialog = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun performInAppUnpair(device: BluetoothDevice, displayName: String) {
        // 1. Cleanly drop any active HID connection & clear saved last_bt_addr first
        BluetoothMouseService.disconnectForUnpair(device.address)
        if (prefs.getString("last_bt_addr", null).equals(device.address, ignoreCase = true)) {
            prefs.edit().remove("last_bt_addr").apply()
        }
        BtDebugLog.log("UI", "In-app Unpair requested for $displayName (${device.address})")

        // 2. Attempt direct removeBond() via reflection; smoothly fallback to Phone BT Settings if OEM/Android 16 restricts it
        val removed = try {
            val method = device.javaClass.getMethod("removeBond")
            (method.invoke(device) as? Boolean) == true
        } catch (e: Exception) {
            BtDebugLog.log("UI", "removeBond() unavailable: ${e.message}")
            false
        }

        if (removed) {
            Toast.makeText(this, "Unpaired $displayName", Toast.LENGTH_SHORT).show()
            uiHandler.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    getValidLastBondedBtAddress()
                    if (btDevicesDialog?.isShowing == true) {
                        btDevicesDialogRefresh?.invoke()
                    }
                    refreshAllUi()
                }
            }, 650L)
        } else {
            Toast.makeText(this, "Tap '$displayName' → Unpair in Settings", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
    }

    private fun showBtPairGuideDialog() {
        if (isFinishing || isDestroyed || BluetoothMouseService.isConnected) return
        if (btPairGuideDialog?.isShowing == true) {
            btPairGuideStatusRefresh?.invoke()
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_bt_pair_guide, null)
        val tvLiveStatus = view.findViewById<TextView>(R.id.tvPairGuideLiveStatus)
        val tvStep1 = view.findViewById<TextView>(R.id.tvPairGuideStep1)
        val tvStep2Title = view.findViewById<TextView>(R.id.tvPairGuideStep2Title)
        val tvStep2Detail = view.findViewById<TextView>(R.id.tvPairGuideStep2Detail)
        val btnPhoneSettings = view.findViewById<Button>(R.id.btnPairGuidePhoneSettings)
        val btnClose = view.findViewById<ImageButton>(R.id.btnPairGuideClose)

        val phoneName = getPhoneBluetoothDisplayName()
        tvStep1.text = "Go to TV Settings → Bluetooth (or Remotes & Accessories)"
        tvStep2Title.text = "Pair your phone"
        tvStep2Detail.text = "Tap 'Add / Pair device' → Select '$phoneName' → Pair (Already listed? Forget it first)"

        val updateLiveStatus = {
            val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            val btOn = try { btAdapter?.isEnabled == true } catch (_: Exception) { false }
            when {
                !btOn -> {
                    tvLiveStatus.text = "● Bluetooth is OFF"
                    tvLiveStatus.setTextColor(ContextCompat.getColor(this, R.color.status_red))
                }
                BluetoothMouseService.isConnecting -> {
                    tvLiveStatus.text = "● Pairing with TV..."
                    tvLiveStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
                }
                BluetoothMouseService.isHidRegistered -> {
                    tvLiveStatus.text = "● Ready • Visible to TV"
                    tvLiveStatus.setTextColor(ContextCompat.getColor(this, R.color.status_green))
                }
                else -> {
                    tvLiveStatus.text = "● Starting..."
                    tvLiveStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
                }
            }
        }
        updateLiveStatus()

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnPhoneSettings.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
        btnClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dismissBtPairGuideDialog()
            btPairingMode = false
            BluetoothMouseService.clearPairingMode(this)
            refreshAllUi()
        }
        dialog.setOnDismissListener {
            if (btPairGuideDialog === dialog) {
                btPairGuideDialog = null
                btPairGuideStatusRefresh = null
            }
        }

        btPairGuideDialog = dialog
        btPairGuideStatusRefresh = updateLiveStatus
        try {
            dialog.show()
        } catch (_: Exception) {
            btPairGuideDialog = null
            btPairGuideStatusRefresh = null
        }
    }

    private fun dismissBtTvConnectHelpDialog() {
        try {
            btTvConnectDialog?.let { dlg ->
                if (dlg.isShowing) dlg.dismiss()
            }
        } catch (_: Exception) {
        }
        btTvConnectDialog = null
    }

    private fun showBtTvConnectHelpDialog() {
        if (isFinishing || isDestroyed || BluetoothMouseService.isConnected) return
        if (btTvConnectDialog?.isShowing == true) return

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_bt_tv_connect, null)
        val tvDeviceTitle = view.findViewById<TextView>(R.id.tvBtHelpDeviceTitle)
        val tvDeviceDetail = view.findViewById<TextView>(R.id.tvBtHelpDeviceDetail)
        val btnOk = view.findViewById<Button>(R.id.btnBtHelpOk)

        val phoneName = getPhoneBluetoothDisplayName()
        tvDeviceTitle.text = "Connect your phone"
        tvDeviceDetail.text = "Tap '$phoneName' → Connect (Keep this app open)"

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnOk.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dismissBtTvConnectHelpDialog()
            BluetoothMouseService.clearTvConnectWait(this)
        }

        btTvConnectDialog = dialog
        try {
            dialog.show()
        } catch (_: Exception) {
            btTvConnectDialog = null
        }
    }

    private fun dismissBtRepairGuideDialog() {
        try {
            btRepairDialog?.let { dlg ->
                if (dlg.isShowing) dlg.dismiss()
            }
        } catch (_: Exception) {
        }
        btRepairDialog = null
    }

    private fun showBtRepairGuideDialog(tvName: String?, allowWhileConnected: Boolean = false) {
        if (isFinishing || isDestroyed) return
        if (!allowWhileConnected && BluetoothMouseService.isConnected) return
        if (btRepairDialog?.isShowing == true) return

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_bt_repair_guide, null)
        val tvTitle = view.findViewById<TextView>(R.id.tvRepairTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvRepairSubtitle)
        val btnQuickReset = view.findViewById<Button>(R.id.btnRepairQuickReset)
        val tvStep1 = view.findViewById<TextView>(R.id.tvRepairStep1)
        val tvStep2 = view.findViewById<TextView>(R.id.tvRepairStep2)
        val btnClose = view.findViewById<ImageButton>(R.id.btnRepairGuideClose)
        val btnPhoneSettings = view.findViewById<Button>(R.id.btnRepairPhoneSettings)
        val btnStartPair = view.findViewById<Button>(R.id.btnRepairStartPair)

        if (allowWhileConnected) {
            tvTitle.text = "Not Working? Quick Fix"
            tvSubtitle.text = "Try Refresh first • Still stuck? Do Try 1 & 2"
            btnQuickReset.visibility = View.VISIBLE
        } else {
            tvTitle.text = "Connection Issue"
            tvSubtitle.text = "Try 1 first • Still stuck? Do Try 2"
            btnQuickReset.visibility = View.GONE
        }

        val phoneName = getPhoneBluetoothDisplayName()
        val safeTvName = tvName?.takeIf { it.isNotBlank() } ?: "your TV"
        tvStep1.text = "Open Phone Bluetooth Settings → Unpair '$safeTvName' → Tap 'Pair New TV'"
        tvStep2.text = "Open TV Bluetooth Settings → Forget '$phoneName'. Unpair on Phone too."

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnQuickReset.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dismissBtRepairGuideDialog()
            triggerBluetoothHardReset()
        }

        btnClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dismissBtRepairGuideDialog()
            BluetoothMouseService.clearRepairPrompt(this)
        }

        btnPhoneSettings.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }

        btnStartPair.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dismissBtRepairGuideDialog()
            BluetoothMouseService.clearRepairPrompt(this)
            startDiscoverableTvPairingMode()
        }

        dialog.setOnDismissListener {
            if (btRepairDialog === dialog) {
                btRepairDialog = null
            }
        }

        btRepairDialog = dialog
        try {
            dialog.show()
        } catch (_: Exception) {
            btRepairDialog = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun buildDebugLogHeader(): String {
        val btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val btOn = try { btAdapter?.isEnabled == true } catch (_: Exception) { false }
        val bondedInfo = try {
            if (hasBtConnectPermission()) {
                btAdapter?.bondedDevices?.joinToString(", ") { d -> "${d.name ?: "?"}(${d.address.takeLast(5)})" }
                    ?.ifBlank { "none" } ?: "none"
            } else {
                "no-perm"
            }
        } catch (_: Exception) {
            "err"
        }
        val lastAddr = prefs.getString("last_bt_addr", "").orEmpty().ifBlank { "none" }
        return buildString {
            append("Control BT-Wi-Fi v1.0 | ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})\n")
            append("BT_ON=$btOn | HidReg=${BluetoothMouseService.isHidRegistered} | Conn=${BluetoothMouseService.isConnected} | Connecting=${BluetoothMouseService.isConnecting} | PairMode=${BluetoothMouseService.isPairingMode} | WaitTv=${BluetoothMouseService.pendingSuggestTvConnect}\n")
            append("Status='${BluetoothMouseService.lastStatusMessage}' | LastAddr=$lastAddr | Bonded=[$bondedInfo]")
        }
    }

    private fun showDebugLogDialog() {
        if (isFinishing || isDestroyed) return
        try {
            debugLogDialog?.dismiss()
        } catch (_: Exception) {
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_debug_log, null)
        val tvMeta = view.findViewById<TextView>(R.id.tvDebugLogMeta)
        val tvContent = view.findViewById<TextView>(R.id.tvDebugLogContent)
        val scroll = view.findViewById<ScrollView>(R.id.scrollDebugLog)
        val btnCopyTop = view.findViewById<ImageButton>(R.id.btnDebugLogCopyTop)
        val btnClose = view.findViewById<ImageButton>(R.id.btnDebugLogClose)
        val btnClear = view.findViewById<Button>(R.id.btnDebugLogClear)
        val btnCopy = view.findViewById<Button>(R.id.btnDebugLogCopy)

        val dialog = AlertDialog.Builder(this).setView(view).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val refreshLog: () -> Unit = {
            tvContent.text = BtDebugLog.getLogText()
            val count = BtDebugLog.getLineCount()
            tvMeta.text = if (count == 0) "Live • Waiting for events" else "Live • $count events recorded"
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        val copyNow: (View) -> Unit = { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val report = BtDebugLog.buildShareableReport(buildDebugLogHeader())
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("ControlBT Debug Log", report))
            Toast.makeText(this, "Debug log copied!", Toast.LENGTH_SHORT).show()
        }

        btnCopyTop.setOnClickListener(copyNow)
        btnCopy.setOnClickListener(copyNow)
        btnClear.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            BtDebugLog.clear()
        }
        btnClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }

        debugLogListener?.let { BtDebugLog.removeListener(it) }
        debugLogListener = refreshLog
        BtDebugLog.addListener(refreshLog)

        dialog.setOnDismissListener {
            debugLogListener?.let { BtDebugLog.removeListener(it) }
            debugLogListener = null
            if (debugLogDialog === dialog) {
                debugLogDialog = null
            }
        }

        debugLogDialog = dialog
        try {
            dialog.show()
            refreshLog()
        } catch (_: Exception) {
            BtDebugLog.removeListener(refreshLog)
            debugLogListener = null
            debugLogDialog = null
        }
    }

    private fun showWifiSetupInfoDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_wifi_info, null)
        val btnClose = view.findViewById<ImageButton>(R.id.btnWifiInfoClose)
        val btnConnect = view.findViewById<Button>(R.id.btnWifiInfoConnect)

        val dialog = AlertDialog.Builder(this).setView(view).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }
        btnConnect.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
            showWifiConnectDialog()
        }
        dialog.show()
    }

    private fun showWifiConnectDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_connect_tv, null)
        val listContainer = view.findViewById<LinearLayout>(R.id.discoveredListContainer)
        val tvScanStatus = view.findViewById<TextView>(R.id.tvScanStatus)
        val etIp = view.findViewById<EditText>(R.id.etManualIp)
        val btnRescan = view.findViewById<Button>(R.id.btnDialogRescan)
        val btnConnect = view.findViewById<Button>(R.id.btnDialogConnect)

        val savedIp = prefs.getString("last_tv_ip", "").orEmpty()
        etIp.setText(savedIp)

        val dialog = AlertDialog.Builder(this).setView(view).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val doConnect: (String) -> Unit = { ip ->
            val cleanIp = ip.trim()
            if (cleanIp.isEmpty()) {
                Toast.makeText(this, "Enter TV IP address", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putString("last_tv_ip", cleanIp).apply()
                AdbRemoteService.connect(this, cleanIp)
                dialog.dismiss()
            }
        }

        val runScan = {
            listContainer.removeAllViews()
            tvScanStatus.text = "Scanning Hotspot / Wi-Fi..."
            tvScanStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_blue))
            scanExecutor.execute {
                val tvs = HotspotTvScanner.scanForAdbTvs(savedIp)
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    listContainer.removeAllViews()
                    if (tvs.isEmpty()) {
                        tvScanStatus.text = "No TV found automatically. Enter IP below."
                        tvScanStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                    } else {
                        tvScanStatus.text = "Tap your TV to connect"
                        tvScanStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                        tvs.forEach { ip ->
                            val itemView = LayoutInflater.from(this)
                                .inflate(R.layout.item_discovered_tv, listContainer, false)
                            val tvNameView = itemView.findViewById<TextView>(R.id.tvDeviceName)
                            val tvIpView = itemView.findViewById<TextView>(R.id.tvDeviceIp)

                            val rememberedName = prefs.getString("tv_name_$ip", null)
                            tvNameView.text = rememberedName ?: "Smart TV"
                            tvIpView.text = ip

                            itemView.setOnClickListener { v ->
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                doConnect(ip)
                            }
                            listContainer.addView(itemView)
                        }
                    }
                }
            }
        }

        btnRescan.setOnClickListener { runScan() }
        btnConnect.setOnClickListener { doConnect(etIp.text.toString()) }
        dialog.show()
        runScan()
    }
}

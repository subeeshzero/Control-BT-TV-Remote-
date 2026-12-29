package com.control.bt7.phone

import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.control.bt7.R
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class TvAppsActivity : AppCompatActivity() {

    private data class TvAppEntry(
        val packageName: String,
        val displayName: String,
        val badgeLetter: String,
        val badgeColor: Int
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val allUserApps = ArrayList<TvAppEntry>()
    private var activeDialog: AlertDialog? = null
    private var operationInProgress = false

    private lateinit var tvHeaderSub: TextView
    private lateinit var tvAppsCountBadge: TextView
    private lateinit var etSearch: EditText
    private lateinit var listContainer: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var stateBox: LinearLayout
    private lateinit var pbLoading: ProgressBar
    private lateinit var tvStateText: TextView
    private lateinit var actionRow: LinearLayout

    private val badgePalette = intArrayOf(
        0xFF2563EB.toInt(),
        0xFF0284C7.toInt(),
        0xFF0D9488.toInt(),
        0xFF16A34A.toInt(),
        0xFF7C3AED.toInt(),
        0xFFD97706.toInt(),
        0xFFDB2777.toInt(),
        0xFF4F46E5.toInt()
    )

    private val pickApkLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        if (!AdbRemoteService.isConnected) {
            Toast.makeText(this, "Connect TV via Wi-Fi first", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val (fileName, fileSize) = queryUriMeta(uri)
        showInstallConfirmAndRunDialog(
            sourceLabel = fileName,
            detailLabel = if (fileSize > 0L) formatSize(fileSize) else "Local APK file",
            localUri = uri,
            directUrl = null
        )
    }

    private val wifiStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val connected = intent?.getBooleanExtra(AdbRemoteService.EXTRA_CONNECTED, false) ?: false
            updateConnectionStateUi(connected)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_apps)

        val root = findViewById<LinearLayout>(R.id.tvAppsRoot)
        val padL = root.paddingLeft
        val padT = root.paddingTop
        val padR = root.paddingRight
        val padB = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(padL, padT + bars.top, padR, padB + bars.bottom)
            insets
        }

        tvHeaderSub = findViewById(R.id.tvAppsHeaderSub)
        tvAppsCountBadge = findViewById(R.id.tvAppsCountBadge)
        etSearch = findViewById(R.id.etSearchTvApps)
        listContainer = findViewById(R.id.tvAppsListContainer)
        scrollView = findViewById(R.id.scrollTvApps)
        stateBox = findViewById(R.id.tvAppsStateBox)
        pbLoading = findViewById(R.id.pbTvAppsLoading)
        tvStateText = findViewById(R.id.tvAppsStateText)
        actionRow = findViewById(R.id.tvAppsActionRow)

        findViewById<ImageButton>(R.id.btnTvAppsBack).setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!operationInProgress) {
                finish()
            }
        }

        findViewById<ImageButton>(R.id.btnTvAppsRefresh).setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!operationInProgress) {
                loadUserAppsFromTv()
            }
        }

        findViewById<LinearLayout>(R.id.btnPickApk).setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) {
                Toast.makeText(this, "Connect TV via Wi-Fi first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (operationInProgress) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            try {
                pickApkLauncher.launch(
                    arrayOf(
                        "application/vnd.android.package-archive",
                        "application/octet-stream",
                        "*/*"
                    )
                )
            } catch (_: Exception) {
                Toast.makeText(this, "Unable to open file picker", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<LinearLayout>(R.id.btnUrlInstall).setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) {
                Toast.makeText(this, "Connect TV via Wi-Fi first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (operationInProgress) return@setOnClickListener
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            showUrlInputDialog()
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderFilteredApps(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        updateConnectionStateUi(AdbRemoteService.isConnected)
        if (AdbRemoteService.isConnected) {
            loadUserAppsFromTv()
        }
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            wifiStatusReceiver,
            IntentFilter(AdbRemoteService.BROADCAST_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        updateConnectionStateUi(AdbRemoteService.isConnected)
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(wifiStatusReceiver)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try {
            activeDialog?.dismiss()
        } catch (_: Exception) {
        }
        activeDialog = null
        cleanupStagingCache()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun updateConnectionStateUi(connected: Boolean) {
        val tvName = AdbRemoteService.currentTvName ?: "Android TV"
        actionRow.alpha = if (connected) 1.0f else 0.4f
        if (!connected) {
            tvHeaderSub.text = "Wi-Fi TV Disconnected"
            if (allUserApps.isEmpty()) {
                showState(loading = false, message = "Wi-Fi TV disconnected.\nGo back and connect TV via Wi-Fi.")
            }
        } else {
            val count = allUserApps.size
            tvHeaderSub.text = if (count > 0) "$tvName • $count user apps" else "$tvName • Connected"
        }
    }

    private fun showState(loading: Boolean, message: String) {
        scrollView.visibility = View.GONE
        stateBox.visibility = View.VISIBLE
        pbLoading.visibility = if (loading) View.VISIBLE else View.GONE
        tvStateText.text = message
    }

    private fun loadUserAppsFromTv() {
        if (!AdbRemoteService.isConnected) {
            updateConnectionStateUi(false)
            return
        }
        showState(loading = true, message = "Loading installed TV apps...")
        tvHeaderSub.text = "${AdbRemoteService.currentTvName ?: "Android TV"} • Loading..."

        worker.execute {
            try {
                val rawApps = AdbRemoteService.listUserAppsLive()
                val entries = rawApps.map { raw -> buildAppEntry(raw.packageName, raw.tvLabel) }
                    .sortedBy { it.displayName.lowercase(Locale.US) }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    allUserApps.clear()
                    allUserApps.addAll(entries)
                    val tvName = AdbRemoteService.currentTvName ?: "Android TV"
                    tvHeaderSub.text = "$tvName • ${entries.size} user apps"
                    renderFilteredApps(etSearch.text?.toString().orEmpty())
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    tvHeaderSub.text = "Failed to load apps"
                    showState(
                        loading = false,
                        message = e.message ?: "Could not load TV apps.\nTap Refresh to try again."
                    )
                }
            }
        }
    }

    private fun renderFilteredApps(query: String) {
        val q = query.trim().lowercase(Locale.US)
        val filtered = if (q.isEmpty()) {
            allUserApps
        } else {
            allUserApps.filter {
                it.displayName.lowercase(Locale.US).contains(q) ||
                    it.packageName.lowercase(Locale.US).contains(q)
            }
        }

        tvAppsCountBadge.text = if (filtered.size == 1) "1 app" else "${filtered.size} apps"
        listContainer.removeAllViews()

        if (filtered.isEmpty()) {
            val msg = if (allUserApps.isEmpty()) {
                "No user-installed apps found on TV.\nUse Pick APK or URL Install above."
            } else {
                "No apps matching '$query'"
            }
            showState(loading = false, message = msg)
            return
        }

        stateBox.visibility = View.GONE
        scrollView.visibility = View.VISIBLE

        val inflater = LayoutInflater.from(this)
        for (app in filtered) {
            val row = inflater.inflate(R.layout.item_tv_app, listContainer, false)
            val tvBadge = row.findViewById<TextView>(R.id.tvAppBadgeLetter)
            val tvName = row.findViewById<TextView>(R.id.tvAppItemName)
            val tvPkg = row.findViewById<TextView>(R.id.tvAppItemPkg)

            tvBadge.text = app.badgeLetter
            tvBadge.backgroundTintList = ColorStateList.valueOf(app.badgeColor)
            tvName.text = app.displayName
            tvPkg.text = app.packageName

            row.setOnClickListener { v ->
                if (operationInProgress) return@setOnClickListener
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                showAppInfoDialog(app)
            }
            listContainer.addView(row)
        }
    }

    private fun showUrlInputDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_url_install, null)
        val btnClose = view.findViewById<ImageButton>(R.id.btnUrlDialogClose)
        val etUrl = view.findViewById<EditText>(R.id.etApkDirectUrl)
        val btnPaste = view.findViewById<Button>(R.id.btnUrlPaste)
        val btnContinue = view.findViewById<Button>(R.id.btnUrlContinue)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val proceed = {
            val rawUrl = etUrl.text?.toString()?.trim().orEmpty()
            if (!rawUrl.startsWith("http://", ignoreCase = true) &&
                !rawUrl.startsWith("https://", ignoreCase = true)
            ) {
                Toast.makeText(this, "Enter a valid http:// or https:// APK link", Toast.LENGTH_SHORT).show()
            } else {
                dialog.dismiss()
                val host = try { URL(rawUrl).host } catch (_: Exception) { "Direct link" }
                val fileName = guessFileNameFromUrl(rawUrl)
                showInstallConfirmAndRunDialog(
                    sourceLabel = fileName,
                    detailLabel = host,
                    localUri = null,
                    directUrl = rawUrl
                )
            }
        }

        btnClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }

        btnPaste.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (clipText.isNotEmpty()) {
                etUrl.setText(clipText)
                etUrl.setSelection(clipText.length)
            } else {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        btnContinue.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            proceed()
        }

        etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                proceed()
                true
            } else {
                false
            }
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun showInstallConfirmAndRunDialog(
        sourceLabel: String,
        detailLabel: String,
        localUri: Uri?,
        directUrl: String?
    ) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_apk_install, null)
        val ivIcon = view.findViewById<ImageView>(R.id.ivApkDialogIcon)
        val tvTitle = view.findViewById<TextView>(R.id.tvApkDialogTitle)
        val tvSub = view.findViewById<TextView>(R.id.tvApkDialogSub)
        val progressBox = view.findViewById<LinearLayout>(R.id.apkProgressContainer)
        val tvLiveStatus = view.findViewById<TextView>(R.id.tvApkLiveStatus)
        val tvLiveDetail = view.findViewById<TextView>(R.id.tvApkLiveDetail)
        val pbHorizontal = view.findViewById<ProgressBar>(R.id.pbApkHorizontal)
        val tvResultMsg = view.findViewById<TextView>(R.id.tvApkResultMsg)
        val confirmButtons = view.findViewById<LinearLayout>(R.id.apkConfirmButtons)
        val btnCancel = view.findViewById<Button>(R.id.btnApkCancel)
        val btnInstall = view.findViewById<Button>(R.id.btnApkInstall)
        val resultButtons = view.findViewById<LinearLayout>(R.id.apkResultButtons)
        val btnDone = view.findViewById<Button>(R.id.btnApkDone)
        val btnOpen = view.findViewById<Button>(R.id.btnApkOpen)

        tvTitle.text = if (directUrl != null) "Download & Install on TV?" else "Install on TV?"
        tvSub.text = "$sourceLabel • $detailLabel"

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        var installedPkgName: String? = null
        var didSucceed = false

        btnCancel.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }

        btnDone.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
            if (didSucceed) {
                loadUserAppsFromTv()
            }
        }

        btnOpen.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val pkg = installedPkgName
            if (!pkg.isNullOrBlank()) {
                AdbRemoteService.launchPackage(pkg)
                Toast.makeText(this, "Opening on TV...", Toast.LENGTH_SHORT).show()
            }
            dialog.dismiss()
            if (didSucceed) {
                loadUserAppsFromTv()
            }
        }

        btnInstall.setOnClickListener { v ->
            if (!AdbRemoteService.isConnected) {
                Toast.makeText(this, "TV Wi-Fi disconnected", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            operationInProgress = true

            // Switch cleanly to Stage 2 (Live Progress, locked dialog, zero buttons!)
            confirmButtons.visibility = View.GONE
            resultButtons.visibility = View.GONE
            tvResultMsg.visibility = View.GONE
            progressBox.visibility = View.VISIBLE
            tvTitle.text = if (directUrl != null) "Downloading APK..." else "Installing on TV..."
            tvLiveStatus.text = if (directUrl != null) "Connecting to download link..." else "Preparing APK..."
            tvLiveDetail.visibility = View.GONE
            pbHorizontal.isIndeterminate = true

            worker.execute {
                val stageFile = createStagingApkFile()
                try {
                    if (directUrl != null) {
                        downloadApkFromUrl(directUrl, stageFile) { downloaded, total ->
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                if (total > 0L) {
                                    val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                    pbHorizontal.isIndeterminate = false
                                    pbHorizontal.progress = pct
                                    tvLiveStatus.text = "Downloading... $pct%"
                                    tvLiveDetail.visibility = View.VISIBLE
                                    tvLiveDetail.text = "${formatSize(downloaded)} / ${formatSize(total)}"
                                } else {
                                    pbHorizontal.isIndeterminate = true
                                    tvLiveStatus.text = "Downloading..."
                                    tvLiveDetail.visibility = View.VISIBLE
                                    tvLiveDetail.text = "${formatSize(downloaded)} downloaded"
                                }
                            }
                        }
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            tvLiveStatus.text = "Downloaded ✓  Verifying APK..."
                            tvLiveDetail.text = formatSize(stageFile.length())
                        }
                    } else if (localUri != null) {
                        copyUriToFile(localUri, stageFile)
                    } else {
                        throw IOException("No APK source selected")
                    }

                    // Validate APK ZIP magic header ("PK") so HTML pages fail cleanly!
                    if (!isValidApkZipHeader(stageFile)) {
                        throw IOException(
                            if (directUrl != null) {
                                "Link is not a direct APK file (received webpage or invalid file)."
                            } else {
                                "Selected file is not a valid APK file."
                            }
                        )
                    }

                    // Extract real App Label, Version & Package Name from the APK
                    val meta = readApkArchiveMeta(stageFile)
                    installedPkgName = meta.packageName
                    val niceTitle = meta.appLabel?.takeIf { it.isNotBlank() } ?: sourceLabel
                    val niceSub = buildString {
                        append(niceTitle)
                        if (!meta.versionName.isNullOrBlank()) append(" v${meta.versionName}")
                        append(" • ")
                        append(formatSize(stageFile.length()))
                    }

                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        tvTitle.text = "Installing on TV..."
                        tvSub.text = niceSub
                        tvLiveStatus.text = "Sending to TV... 0%"
                        tvLiveDetail.visibility = View.VISIBLE
                        tvLiveDetail.text = "0 KB / ${formatSize(stageFile.length())}"
                        pbHorizontal.isIndeterminate = false
                        pbHorizontal.progress = 0
                    }

                    // Push to TV & run silent pm install -r -t (with automatic TV temp cleanup!)
                    val (ok, msg) = AdbRemoteService.installApkFile(stageFile) { stage, pct, sent, tot ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (stage == "sending") {
                                pbHorizontal.isIndeterminate = false
                                pbHorizontal.progress = pct
                                tvLiveStatus.text = "Sending to TV... $pct%"
                                tvLiveDetail.visibility = View.VISIBLE
                                tvLiveDetail.text = "${formatSize(sent)} / ${formatSize(tot)}"
                            } else {
                                pbHorizontal.isIndeterminate = true
                                tvLiveStatus.text = "Installing on TV..."
                                tvLiveDetail.visibility = View.VISIBLE
                                tvLiveDetail.text = "Please wait, do not disconnect Wi-Fi"
                            }
                        }
                    }

                    runOnUiThread {
                        operationInProgress = false
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        progressBox.visibility = View.GONE
                        resultButtons.visibility = View.VISIBLE
                        tvResultMsg.visibility = View.VISIBLE
                        if (ok) {
                            didSucceed = true
                            ivIcon.setImageResource(R.drawable.ic_check_green)
                            tvTitle.text = "App installed"
                            tvResultMsg.text = "$niceTitle was installed successfully on your TV."
                            btnOpen.visibility = if (!installedPkgName.isNullOrBlank()) View.VISIBLE else View.GONE
                        } else {
                            didSucceed = false
                            ivIcon.setImageResource(R.drawable.ic_error_red)
                            tvTitle.text = "Install failed"
                            tvResultMsg.text = msg
                            btnOpen.visibility = View.GONE
                        }
                    }
                } catch (e: Exception) {
                    val err = e.message?.takeIf { it.isNotBlank() } ?: "Download or install failed"
                    runOnUiThread {
                        operationInProgress = false
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        progressBox.visibility = View.GONE
                        resultButtons.visibility = View.VISIBLE
                        tvResultMsg.visibility = View.VISIBLE
                        ivIcon.setImageResource(R.drawable.ic_error_red)
                        tvTitle.text = if (directUrl != null && !err.contains("TV", true)) {
                            "Download failed"
                        } else {
                            "Install failed"
                        }
                        tvResultMsg.text = err
                        btnOpen.visibility = View.GONE
                    }
                } finally {
                    try {
                        stageFile.delete()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun showAppInfoDialog(app: TvAppEntry) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_tv_app_info, null)
        val tvBadge = view.findViewById<TextView>(R.id.tvInfoBadgeLetter)
        val tvName = view.findViewById<TextView>(R.id.tvInfoAppName)
        val tvPkg = view.findViewById<TextView>(R.id.tvInfoAppPkg)
        val btnClose = view.findViewById<ImageButton>(R.id.btnInfoDialogClose)

        val actionsBox = view.findViewById<LinearLayout>(R.id.appInfoActionsBox)
        val btnOpen = view.findViewById<Button>(R.id.btnInfoOpen)
        val btnForceStop = view.findViewById<Button>(R.id.btnInfoForceStop)
        val btnUninstall = view.findViewById<Button>(R.id.btnInfoUninstall)

        val confirmBox = view.findViewById<LinearLayout>(R.id.appInfoConfirmUninstallBox)
        val tvConfirmMsg = view.findViewById<TextView>(R.id.tvInfoConfirmMsg)
        val btnConfirmCancel = view.findViewById<Button>(R.id.btnInfoConfirmCancel)
        val btnConfirmUninstall = view.findViewById<Button>(R.id.btnInfoConfirmUninstall)

        val statusBox = view.findViewById<LinearLayout>(R.id.appInfoStatusBox)
        val tvStatusText = view.findViewById<TextView>(R.id.tvInfoStatusText)
        val pbUninstall = view.findViewById<ProgressBar>(R.id.pbInfoUninstall)
        val btnDone = view.findViewById<Button>(R.id.btnInfoDone)

        tvBadge.text = app.badgeLetter
        tvBadge.backgroundTintList = ColorStateList.valueOf(app.badgeColor)
        tvName.text = app.displayName
        tvPkg.text = app.packageName
        tvConfirmMsg.text = "Uninstall '${app.displayName}' from your TV? App data will be removed."

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        var uninstalledOk = false

        btnClose.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }

        btnOpen.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            AdbRemoteService.launchPackage(app.packageName)
            Toast.makeText(this, "Opening ${app.displayName} on TV...", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        var forceStopLocked = false
        var forceStopCooldownTask: Runnable? = null

        btnForceStop.setOnClickListener { v ->
            if (forceStopLocked) return@setOnClickListener
            forceStopLocked = true
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            btnForceStop.isEnabled = false
            btnForceStop.alpha = 0.5f
            btnForceStop.text = "Stopping..."

            worker.execute {
                val ok = AdbRemoteService.forceStopPackage(app.packageName)
                runOnUiThread {
                    if (isFinishing || isDestroyed || !dialog.isShowing) return@runOnUiThread
                    btnForceStop.text = if (ok) "Stopped ✓" else "Failed"
                    Toast.makeText(
                        this,
                        if (ok) "Force stopped ${app.displayName}" else "Force stop failed",
                        Toast.LENGTH_SHORT
                    ).show()

                    forceStopCooldownTask?.let { btnForceStop.removeCallbacks(it) }
                    val unlockTask = Runnable {
                        forceStopCooldownTask = null
                        forceStopLocked = false
                        btnForceStop.isEnabled = true
                        btnForceStop.alpha = 1.0f
                        btnForceStop.text = "Force Stop"
                    }
                    forceStopCooldownTask = unlockTask
                    btnForceStop.postDelayed(unlockTask, 2500L)
                }
            }
        }

        dialog.setOnDismissListener {
            forceStopCooldownTask?.let { btnForceStop.removeCallbacks(it) }
            forceStopCooldownTask = null
        }

        btnUninstall.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            actionsBox.visibility = View.GONE
            confirmBox.visibility = View.VISIBLE
        }

        btnConfirmCancel.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            confirmBox.visibility = View.GONE
            actionsBox.visibility = View.VISIBLE
        }

        btnConfirmUninstall.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            operationInProgress = true
            btnClose.visibility = View.GONE
            confirmBox.visibility = View.GONE
            statusBox.visibility = View.VISIBLE
            pbUninstall.visibility = View.VISIBLE
            btnDone.visibility = View.GONE
            tvStatusText.text = "Uninstalling ${app.displayName}..."
            tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_primary))

            worker.execute {
                val (ok, msg) = AdbRemoteService.uninstallPackage(app.packageName)
                runOnUiThread {
                    operationInProgress = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    pbUninstall.visibility = View.GONE
                    btnDone.visibility = View.VISIBLE
                    uninstalledOk = ok
                    if (ok) {
                        tvStatusText.text = "Uninstall Success"
                        tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_green))
                    } else {
                        tvStatusText.text = "Uninstall failed: $msg"
                        tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_red))
                    }
                }
            }
        }

        btnDone.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
            if (uninstalledOk) {
                loadUserAppsFromTv()
            }
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun downloadApkFromUrl(
        startUrl: String,
        destFile: File,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) {
        var currentUrl = startUrl
        var redirects = 0
        var conn: HttpURLConnection? = null
        try {
            while (redirects < 8) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Android 14; Mobile) ControlBT-WiFi/1.0")
                    setRequestProperty("Accept", "*/*")
                }
                c.connect()
                val code = c.responseCode
                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == 307 || code == 308
                ) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) {
                        throw IOException("Broken redirect from server")
                    }
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    c.disconnect()
                    throw IOException("Download failed (HTTP $code)")
                }
                conn = c
                break
            }

            val activeConn = conn ?: throw IOException("Too many redirects")
            val total = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                activeConn.contentLengthLong
            } else {
                activeConn.contentLength.toLong()
            }

            activeConn.inputStream.use { input ->
                FileOutputStream(destFile).use { fos ->
                    val buf = ByteArray(16384)
                    var downloaded = 0L
                    var lastReported = -1L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        downloaded += n
                        if (downloaded - lastReported >= 65536L || (total > 0L && downloaded >= total)) {
                            lastReported = downloaded
                            onProgress(downloaded, total)
                        }
                    }
                    fos.flush()
                    if (downloaded <= 0L) {
                        throw IOException("Downloaded file is empty")
                    }
                    onProgress(downloaded, if (total > 0L) total else downloaded)
                }
            }
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun copyUriToFile(uri: Uri, destFile: File) {
        val input = contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot read selected APK file")
        input.use { ins ->
            FileOutputStream(destFile).use { fos ->
                val buf = ByteArray(32768)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                }
                fos.flush()
            }
        }
    }

    private fun isValidApkZipHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return try {
            val magic = ByteArray(4)
            FileInputStream(file).use { fis ->
                if (fis.read(magic) != 4) return false
            }
            magic[0] == 0x50.toByte() &&
                magic[1] == 0x4B.toByte() &&
                magic[2] == 0x03.toByte() &&
                magic[3] == 0x04.toByte()
        } catch (_: Exception) {
            false
        }
    }

    private data class ApkArchiveMeta(
        val packageName: String?,
        val appLabel: String?,
        val versionName: String?
    )

    private fun readApkArchiveMeta(file: File): ApkArchiveMeta {
        return try {
            val pm = packageManager
            val info: PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(file.absolutePath, 0)
            }
            if (info == null) return ApkArchiveMeta(null, null, null)
            val appInfo = info.applicationInfo
            val label = if (appInfo != null) {
                appInfo.sourceDir = file.absolutePath
                appInfo.publicSourceDir = file.absolutePath
                try {
                    appInfo.loadLabel(pm)?.toString()?.trim()
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
            ApkArchiveMeta(info.packageName, label, info.versionName)
        } catch (_: Exception) {
            ApkArchiveMeta(null, null, null)
        }
    }

    private fun createStagingApkFile(): File {
        val dir = File(cacheDir, "apk_stage")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "stage_${System.currentTimeMillis()}.apk")
    }

    private fun cleanupStagingCache() {
        try {
            val dir = File(cacheDir, "apk_stage")
            if (dir.exists()) {
                dir.listFiles()?.forEach { f -> f.delete() }
                dir.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = "selected.apk"
        var size = -1L
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) {
                        val n = cursor.getString(nameIdx)
                        if (!n.isNullOrBlank()) name = n
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return Pair(name, size)
    }

    private fun guessFileNameFromUrl(rawUrl: String): String {
        return try {
            val path = URL(rawUrl).path.orEmpty()
            val last = path.substringAfterLast('/').trim()
            if (last.isNotBlank() && last.length <= 48) last else "download.apk"
        } catch (_: Exception) {
            "download.apk"
        }
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.1f MB", mb)
    }

    private fun buildAppEntry(pkg: String, liveTvLabel: String?): TvAppEntry {
        val friendly = liveTvLabel?.takeIf { it.isNotBlank() } ?: formatFriendlyAppName(pkg)
        val letter = friendly.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "A"
        val color = badgePalette[abs(pkg.hashCode()) % badgePalette.size]
        return TvAppEntry(pkg, friendly, letter, color)
    }

    private fun formatFriendlyAppName(pkg: String): String {
        val skip = setOf("com", "org", "net", "in", "io", "app", "android", "tv", "mobile", "client", "free", "pro", "ad", "release")
        val parts = pkg.split('.', '_').filter { it.isNotBlank() }
        val meaningful = parts.filter { it.lowercase(Locale.US) !in skip }
        val chosen = when {
            meaningful.isNotEmpty() -> meaningful.takeLast(2)
            parts.isNotEmpty() -> parts.takeLast(2)
            else -> listOf(pkg)
        }
        return chosen.joinToString(" ") { seg ->
            seg.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString() }
        }
    }
}

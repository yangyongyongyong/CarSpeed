package com.thomas.carspeed

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.CheckBox
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar

class StatusActivity : AppCompatActivity() {
    private lateinit var toolbar: MaterialToolbar
    private lateinit var tvSummary: TextView
    private lateinit var tvLocationStatus: TextView
    private lateinit var tvCameraStatus: TextView
    private lateinit var tvMicrophoneStatus: TextView
    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvNotificationStatus: TextView
    private lateinit var tvGpsStatus: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var btnLocation: Button
    private lateinit var btnCamera: Button
    private lateinit var btnMicrophone: Button
    private lateinit var btnOverlay: Button
    private lateinit var btnNotification: Button
    private lateinit var btnGps: Button
    private lateinit var btnBattery: Button
    private lateinit var rowBluetooth: View
    private lateinit var tvBluetoothStatus: TextView
    private lateinit var btnBluetooth: Button
    private lateinit var tvUpdateStatus: TextView
    private lateinit var cbAutoUpdate: CheckBox
    private lateinit var btnUpdateAction: Button
    private lateinit var tvDiagSummary: TextView
    private lateinit var tvDiagUploadStatus: TextView
    private lateinit var btnDiagUpload: Button
    private lateinit var btnDiagView: Button
    private lateinit var btnDiagCopy: Button
    private lateinit var btnDiagShare: Button
    private lateinit var btnDiagClear: Button
    private val diagUploadExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var diagUploading = false
    private lateinit var btnTogglePermissions: Button
    private lateinit var permissionsContainer: View
    private var permissionsExpanded: Boolean? = null
    private val updateHandler = Handler(Looper.getMainLooper())
    private var updatingAutoCheck = false
    private val updateRefresh = object : Runnable {
        override fun run() {
            renderUpdate()
            updateHandler.postDelayed(this, 1_000L)
        }
    }

    private val requestLocationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            render()
        }

    private val requestNotificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            render()
        }

    private val requestCameraLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            render()
        }

    private val requestMicrophoneLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            render()
        }

    private val requestBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_status)

        toolbar = findViewById(R.id.toolbar)
        tvSummary = findViewById(R.id.tvSummary)
        tvLocationStatus = findViewById(R.id.tvLocationStatus)
        tvCameraStatus = findViewById(R.id.tvCameraStatus)
        tvMicrophoneStatus = findViewById(R.id.tvMicrophoneStatus)
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        tvNotificationStatus = findViewById(R.id.tvNotificationStatus)
        tvGpsStatus = findViewById(R.id.tvGpsStatus)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        btnLocation = findViewById(R.id.btnLocation)
        btnCamera = findViewById(R.id.btnCamera)
        btnMicrophone = findViewById(R.id.btnMicrophone)
        btnOverlay = findViewById(R.id.btnOverlay)
        btnNotification = findViewById(R.id.btnNotification)
        btnGps = findViewById(R.id.btnGps)
        btnBattery = findViewById(R.id.btnBattery)
        rowBluetooth = findViewById(R.id.rowBluetooth)
        tvBluetoothStatus = findViewById(R.id.tvBluetoothStatus)
        btnBluetooth = findViewById(R.id.btnBluetooth)
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus)
        cbAutoUpdate = findViewById(R.id.cbAutoUpdate)
        btnUpdateAction = findViewById(R.id.btnUpdateAction)
        tvDiagSummary = findViewById(R.id.tvDiagSummary)
        tvDiagUploadStatus = findViewById(R.id.tvDiagUploadStatus)
        btnDiagUpload = findViewById(R.id.btnDiagUpload)
        btnDiagView = findViewById(R.id.btnDiagView)
        btnDiagCopy = findViewById(R.id.btnDiagCopy)
        btnDiagShare = findViewById(R.id.btnDiagShare)
        btnDiagClear = findViewById(R.id.btnDiagClear)
        btnTogglePermissions = findViewById(R.id.btnTogglePermissions)
        permissionsContainer = findViewById(R.id.permissionsContainer)

        toolbar.setNavigationOnClickListener { finish() }

        btnLocation.setOnClickListener {
            val permissions = arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            requestOrOpenSettings(permissions) { requestLocationLauncher.launch(permissions) }
        }
        btnCamera.setOnClickListener {
            requestOrOpenSettings(arrayOf(Manifest.permission.CAMERA)) {
                requestCameraLauncher.launch(Manifest.permission.CAMERA)
            }
        }
        btnMicrophone.setOnClickListener {
            requestOrOpenSettings(arrayOf(Manifest.permission.RECORD_AUDIO)) {
                requestMicrophoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            btnBluetooth.setOnClickListener {
                requestOrOpenSettings(arrayOf(Manifest.permission.BLUETOOTH_CONNECT)) {
                    requestBluetoothLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
        } else {
            rowBluetooth.visibility = View.GONE
        }
        btnOverlay.setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
        btnNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !DashcamNotificationGuard.hasRuntimeNotificationPermission(this)
            ) {
                requestOrOpenSettings(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) {
                    requestNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                openNotificationSettings()
            }
        }
        btnGps.setOnClickListener {
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
        btnBattery.setOnClickListener {
            openBatteryOptimizationSettings()
        }
        setupUpdateControls()
        setupDiagControls()
        btnTogglePermissions.setOnClickListener {
            permissionsExpanded = !(permissionsExpanded ?: true)
            applyPermissionsCollapseState()
        }
    }

    override fun onResume() {
        super.onResume()
        render()
        renderUpdate()
        renderDiagnostics()
        updateHandler.removeCallbacks(updateRefresh)
        updateHandler.postDelayed(updateRefresh, 1_000L)
    }

    override fun onPause() {
        updateHandler.removeCallbacks(updateRefresh)
        super.onPause()
    }

    override fun onDestroy() {
        diagUploadExecutor.shutdown()
        super.onDestroy()
    }



    private fun setupDiagControls() {
        btnDiagUpload.setOnClickListener { promptUploadLogs() }
        btnDiagView.setOnClickListener {
            val report = AppDiagnosticLog.buildReport(this)
            val scroll = android.widget.ScrollView(this).apply {
                val tv = TextView(this@StatusActivity).apply {
                    text = report
                    textSize = 12f
                    setPadding(32, 24, 32, 24)
                    setTextIsSelectable(true)
                }
                addView(tv)
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.diag_dialog_title)
                .setView(scroll)
                .setPositiveButton(R.string.diag_copy_report) { _, _ ->
                    if (AppDiagnosticLog.copyReportToClipboard(this)) {
                        Toast.makeText(this, R.string.diag_copied, Toast.LENGTH_SHORT).show()
                    }
                }
                .setNeutralButton(R.string.diag_share_report) { _, _ ->
                    shareDiagnostics()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        btnDiagCopy.setOnClickListener {
            if (AppDiagnosticLog.copyReportToClipboard(this)) {
                Toast.makeText(this, R.string.diag_copied, Toast.LENGTH_SHORT).show()
            }
        }
        btnDiagShare.setOnClickListener { shareDiagnostics() }
        btnDiagClear.setOnClickListener {
            AppDiagnosticLog.clearLogs(this)
            renderDiagnostics()
            Toast.makeText(this, R.string.diag_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareDiagnostics() {
        val intent = AppDiagnosticLog.shareReportFile(this)
        if (intent == null) {
            Toast.makeText(this, R.string.diag_share_failed, Toast.LENGTH_SHORT).show()
            return
        }
        tryStartActivity(Intent.createChooser(intent, getString(R.string.diag_share_title)))
    }

    private fun renderDiagnostics() {
        tvDiagSummary.text = AppDiagnosticLog.summary(this)
        tvDiagUploadStatus.text = if (diagUploading) {
            getString(R.string.diag_uploading_server)
        } else {
            LogUploadClient.lastSummary(this)
        }
        btnDiagUpload.isEnabled = !diagUploading
        btnDiagUpload.setText(if (diagUploading) R.string.diag_uploading_server else R.string.diag_upload_server)
    }

    private fun promptUploadLogs() {
        if (diagUploading) return
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, (10 * density).toInt(), pad, (4 * density).toInt())
        }
        container.addView(TextView(this).apply {
            text = getString(R.string.diag_upload_dialog_desc)
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@StatusActivity, R.color.text_secondary))
        })
        val inputLayout = layoutInflater.cloneInContext(
            android.view.ContextThemeWrapper(this, R.style.ThemeOverlay_CarSpeed_Dialog)
        ).inflate(R.layout.dialog_text_field, container, false)
        val til = inputLayout.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.tilDialogInput)
        val et = inputLayout.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.etDialogInput)
        til.hint = getString(R.string.diag_upload_note_hint)
        if (AppDiagnosticLog.hasCrashLog(this)) {
            et.setText("点击查路线跳回首页")
        }
        val chipsRow = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, (10 * density).toInt(), 0, (4 * density).toInt())
        }
        val chipsInner = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
        }
        listOf("点击查路线跳回首页", "地址联想无候选", "测速雷达漏报/无测速异常").forEach { preset ->
            val chip = com.google.android.material.button.MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = preset
                textSize = 12f
                isAllCaps = false
                setOnClickListener {
                    et.setText(preset)
                    et.setSelection(preset.length)
                }
            }
            chipsInner.addView(
                chip,
                android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * density).toInt() }
            )
        }
        chipsRow.addView(chipsInner)
        container.addView(chipsRow)
        container.addView(inputLayout)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.diag_upload_dialog_title)
            .setView(container)
            .setPositiveButton(R.string.diag_upload_submit, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val note = et.text?.toString().orEmpty()
                if (!LogUploadPolicy.validIssueDescription(note)) {
                    til.error = getString(R.string.diag_upload_note_hint)
                    return@setOnClickListener
                }
                dialog.dismiss()
                startUploadLogs(note)
            }
        }
        dialog.show()
    }

    private fun startUploadLogs(note: String) {
        if (diagUploading) return
        diagUploading = true
        renderDiagnostics()
        diagUploadExecutor.execute {
            val result = LogUploadClient.upload(this, note)
            runOnUiThread {
                diagUploading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderDiagnostics()
                val dialog = AlertDialog.Builder(this)
                    .setTitle(if (result.ok) "日志上传成功" else "日志上传失败")
                    .setMessage(result.message)
                    .setPositiveButton(android.R.string.ok, null)
                if (result.ok && result.logId.isNotEmpty()) {
                    dialog.setNeutralButton(R.string.diag_upload_copy_id) { _, _ ->
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("carspeed-log-id", "${result.logId}\nUID: ${result.deviceUid}"))
                        Toast.makeText(this, R.string.diag_upload_id_copied, Toast.LENGTH_SHORT).show()
                    }
                }
                dialog.show()
            }
        }
    }

    private fun applyPermissionsCollapseState() {
        val expanded = permissionsExpanded ?: true
        permissionsContainer.visibility = if (expanded) View.VISIBLE else View.GONE
        btnTogglePermissions.setText(
            if (expanded) R.string.status_permissions_collapse else R.string.status_permissions_expand
        )
    }

    private fun setupUpdateControls() {
        cbAutoUpdate.setOnCheckedChangeListener { _, checked ->
            if (updatingAutoCheck) return@setOnCheckedChangeListener
            AppUpdateManager.setAutoEnabled(this, checked)
            renderUpdate()
        }
        btnUpdateAction.setOnClickListener {
            val snap = AppUpdateManager.snapshot(this)
            if (snap.updateReady) {
                if (!AppUpdateManager.canInstallPackages(this)) {
                    Toast.makeText(this, R.string.update_install_permission_required, Toast.LENGTH_LONG).show()
                    tryStartActivity(AppUpdateManager.installPermissionIntent(this))
                } else if (!AppUpdateManager.openInstaller(this)) {
                    Toast.makeText(this, R.string.update_installer_failed, Toast.LENGTH_SHORT).show()
                }
            } else {
                AppUpdateManager.checkNow(this, manual = true)
                renderUpdate()
            }
        }
    }

    private fun renderUpdate() {
        val snap = AppUpdateManager.snapshot(this)
        updatingAutoCheck = true
        cbAutoUpdate.isChecked = snap.autoEnabled
        updatingAutoCheck = false
        tvUpdateStatus.text = snap.status
        btnUpdateAction.isEnabled = !snap.checking && !snap.downloading
        btnUpdateAction.text = when {
            snap.downloading -> getString(R.string.update_downloading)
            snap.checking -> getString(R.string.update_checking)
            snap.updateReady -> getString(R.string.update_install_now)
            else -> getString(R.string.update_check_now)
        }
    }

    private fun render() {
        val locationOk = OverlayController.hasLocationPermission(this)
        val cameraOk = OverlayController.hasCameraPermission(this)
        val microphoneOk = hasMicrophonePermission()
        val overlayOk = OverlayController.hasOverlayPermission(this)
        val notificationOk = DashcamNotificationGuard.canShowRecordingNotification(this)
        val gpsOk = isGpsEnabled()
        val batteryOk = isIgnoringBatteryOptimizations()

        val mustHaveOk = locationOk && cameraOk && microphoneOk && overlayOk && notificationOk && gpsOk && batteryOk
        if (permissionsExpanded == null) {
            permissionsExpanded = !mustHaveOk
        }
        applyPermissionsCollapseState()
        tvSummary.text = if (mustHaveOk) {
            getString(R.string.status_summary_ready)
        } else {
            getString(R.string.status_summary_need_fix)
        }

        tvLocationStatus.text = statusText(
            locationOk,
            getString(R.string.status_location_ok),
            getString(R.string.status_location_bad)
        )
        tvCameraStatus.text = statusText(
            cameraOk,
            getString(R.string.status_camera_ok),
            getString(R.string.status_camera_bad)
        )
        tvMicrophoneStatus.text = statusText(
            microphoneOk,
            getString(R.string.status_microphone_ok),
            getString(R.string.status_microphone_bad)
        )
        tvOverlayStatus.text = statusText(
            overlayOk,
            getString(R.string.status_overlay_ok),
            getString(R.string.status_overlay_bad)
        )
        tvNotificationStatus.text = statusText(
            notificationOk,
            getString(R.string.status_notification_ok),
            getString(R.string.status_notification_bad)
        )
        tvGpsStatus.text = statusText(
            gpsOk,
            getString(R.string.status_gps_ok),
            getString(R.string.status_gps_bad)
        )
        tvBatteryStatus.text = if (batteryOk) {
            getString(R.string.status_battery_ok)
        } else {
            getString(R.string.status_battery_warn)
        }

        btnLocation.isEnabled = !locationOk
        btnCamera.isEnabled = !cameraOk
        btnMicrophone.isEnabled = !microphoneOk
        btnOverlay.isEnabled = !overlayOk
        btnNotification.isEnabled = !notificationOk
        btnGps.isEnabled = !gpsOk
        btnBattery.isEnabled = !batteryOk

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val bluetoothOk = isGranted(Manifest.permission.BLUETOOTH_CONNECT)
            tvBluetoothStatus.text = statusText(
                bluetoothOk,
                getString(R.string.status_bluetooth_ok),
                getString(R.string.status_bluetooth_bad)
            )
            btnBluetooth.isEnabled = !bluetoothOk
        }
    }

    // 系统不再弹窗时（用户选过“不再询问”或拒绝两次），只能去应用设置页手动打开。
    private fun requestOrOpenSettings(permissions: Array<String>, request: () -> Unit) {
        val prefs = getSharedPreferences(PREFS_PERMISSION_ASKED, Context.MODE_PRIVATE)
        val askedBefore = permissions.any { prefs.getBoolean(it, false) }
        val blocked = askedBefore && permissions.none { !isGranted(it) && shouldShowRequestPermissionRationale(it) }
        if (blocked) {
            Toast.makeText(this, R.string.status_permission_denied_settings, Toast.LENGTH_LONG).show()
            tryStartActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        prefs.edit().apply { permissions.forEach { putBoolean(it, true) } }.apply()
        request()
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun statusText(ok: Boolean, okText: String, badText: String): String {
        return if (ok) okText else badText
    }

    private fun isGpsEnabled(): Boolean {
        val manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return try {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun hasMicrophonePermission(): Boolean = isGranted(Manifest.permission.RECORD_AUDIO)

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openBatteryOptimizationSettings() {
        if (!isIgnoringBatteryOptimizations()) {
            val requestIntent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            if (tryStartActivity(requestIntent)) return
        }
        if (tryStartActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return
        tryStartActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
    }

    private fun openNotificationSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, DashcamNotificationGuard.CHANNEL_ID)
            if (tryStartActivity(channelIntent)) return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val appNotificationIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            if (tryStartActivity(appNotificationIntent)) return
        }
        tryStartActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
    }

    private fun tryStartActivity(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private companion object {
        const val PREFS_PERMISSION_ASKED = "status_permission_asked"
    }
}

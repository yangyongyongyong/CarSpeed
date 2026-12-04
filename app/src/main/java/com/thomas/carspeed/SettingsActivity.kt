package com.thomas.carspeed

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar

/** 设置中心：按使用场景分组，避免录像、雷达、地图和诊断入口散落在首页。 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var tvRecordingSummary: TextView
    private lateinit var tvTriggersSummary: TextView
    private lateinit var tvRadarSummary: TextView
    private lateinit var tvMapsSummary: TextView
    private lateinit var tvSystemSummary: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        tvRecordingSummary = findViewById(R.id.tvRecordingSummary)
        tvTriggersSummary = findViewById(R.id.tvTriggersSummary)
        tvRadarSummary = findViewById(R.id.tvRadarSummary)
        tvMapsSummary = findViewById(R.id.tvMapsSummary)
        tvSystemSummary = findViewById(R.id.tvSystemSummary)

        findViewById<android.view.View>(R.id.cardRecording).setOnClickListener {
            startActivity(Intent(this, DashcamSettingsActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardTriggers).setOnClickListener {
            startActivity(
                Intent(this, DashcamSettingsActivity::class.java)
                    .putExtra(DashcamSettingsActivity.EXTRA_SCROLL_TO_TRIGGERS, true)
            )
        }
        findViewById<android.view.View>(R.id.cardRadar).setOnClickListener {
            startActivity(Intent(this, RadarAlertSettingsActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardMaps).setOnClickListener {
            startActivity(
                Intent(this, RadarAlertSettingsActivity::class.java)
                    .putExtra(RadarAlertSettingsActivity.EXTRA_SCROLL_TO_MAP, true)
            )
        }
        findViewById<android.view.View>(R.id.cardSystem).setOnClickListener {
            startActivity(Intent(this, StatusActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        renderSummaries()
    }

    private fun renderSummaries() {
        val mode = CameraCapabilities.selectedVideoMode(this)
        val loopGb = getSharedPreferences(MainActivity.PREF_NAME, MODE_PRIVATE)
            .getInt(DashcamSettings.PREF_LOOP_STORAGE_GB, DashcamSettings.DEFAULT_LOOP_STORAGE_GB)
            .coerceIn(DashcamSettings.MIN_LOOP_STORAGE_GB, DashcamSettings.MAX_LOOP_STORAGE_GB)
        val speakerSuffix = if (AudioOutputSettings.isForceSpeakerEnabled(this)) " · 强制手机扬声器" else ""
        tvRecordingSummary.text = "${mode.label} · 循环 ${loopGb} GB$speakerSuffix"

        val triggers = TriggerSettings.load(this)
        tvTriggersSummary.text = when {
            triggers.bluetoothAddresses.isEmpty() -> "未选择车机蓝牙"
            triggers.enabled -> "${triggers.bluetoothAddresses.size} 台车机蓝牙 · 自动启停已配置"
            else -> "${triggers.bluetoothAddresses.size} 台车机蓝牙 · 未启用自动启停"
        }

        val radar = RadarAlertSettingsStore.load(this)
        tvRadarSummary.text = when {
            !radar.enabled -> "未开启"
            radar.startMode == RadarStartMode.BLUETOOTH_AND_SPEED ->
                "车载蓝牙 + ${radar.triggerStartSpeedKmh} km/h 自动启动"
            else -> "常开模式 · 播报间隔 ${radar.thresholdsSeconds.joinToString("/")} 秒"
        }

        val map = MapProviderSettings.load(this)
        val mapReady = when (map.providerMode) {
            MapProviderMode.BAIDU_ONLY -> MapProviderSettings.hasBaiduKey(this)
            MapProviderMode.BAIDU_FIRST -> MapProviderSettings.hasBaiduKey(this) || MapProviderSettings.hasAnyAmapKey(this)
            else -> MapProviderSettings.hasAnyAmapKey(this) || MapProviderSettings.hasBaiduKey(this)
        }
        tvMapsSummary.text = "${getString(map.providerMode.labelRes)} · ${if (mapReady) "Key 已配置" else "未配置 Key"}"

        val version = AppUpdateManager.installedVersionName(this)
        val missing = listOf(
            OverlayController.hasLocationPermission(this),
            OverlayController.hasCameraPermission(this),
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            OverlayController.hasOverlayPermission(this),
            DashcamNotificationGuard.canShowRecordingNotification(this),
            (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        ).count { !it }
        tvSystemSummary.text = "v$version · ${if (missing == 0) "运行权限正常" else "$missing 项权限待处理"}"
    }
}

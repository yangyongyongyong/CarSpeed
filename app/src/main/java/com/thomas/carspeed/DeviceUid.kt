package com.thomas.carspeed

import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * 本机固定日志 UID（`CSP-XXXX-...`）。
 * Android ID 仅在本地参与 SHA-256 哈希，不保存原文、不写日志、不上传。
 */
internal object DeviceUid {
    private const val PREFS = "carspeed_log_uid_prefs"
    private const val KEY_UID = "device_uid"
    private const val KEY_FALLBACK = "fallback_random"

    fun get(context: Context): String {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cached = prefs.getString(KEY_UID, "").orEmpty()
        if (LogUploadPolicy.validDeviceUid(cached)) return cached

        var androidId = runCatching {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty().trim()
        if (androidId.isEmpty()) {
            var fallback = prefs.getString(KEY_FALLBACK, "").orEmpty()
            if (fallback.isEmpty()) {
                fallback = LogUploadPolicy.newInstallId()
                prefs.edit().putString(KEY_FALLBACK, fallback).apply()
            }
            androidId = "fallback:$fallback"
        }
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "${Build.SOC_MANUFACTURER}|${Build.SOC_MODEL}"
        } else {
            "unknown|unknown"
        }
        val material = "CarSpeed|${app.packageName}|$androidId|${Build.MANUFACTURER}|${Build.BRAND}|${Build.MODEL}|${Build.DEVICE}|${Build.HARDWARE}|${Build.BOARD}|$soc"
        val uid = LogUploadPolicy.deriveDeviceUid(material)
        prefs.edit().putString(KEY_UID, uid).apply()
        return uid
    }
}

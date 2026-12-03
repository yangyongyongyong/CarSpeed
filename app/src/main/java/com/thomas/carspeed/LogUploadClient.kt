package com.thomas.carspeed

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 用户明确点击后生成脱敏诊断 ZIP 并直接 POST 到服务端，不自动静默上传。 */
internal object LogUploadClient {
    private const val PREFS = "carspeed_log_upload_prefs"
    private const val KEY_INSTALL_ID = "install_id"
    private const val KEY_LAST_ID = "last_log_id"
    private const val KEY_LAST_AT = "last_upload_at"
    private const val KEY_LAST_STATUS = "last_status"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    data class Result(
        val ok: Boolean,
        val logId: String = "",
        val deviceUid: String = "",
        val message: String,
        val httpStatus: Int = 0
    )

    fun installId(context: Context): String {
        val sp = prefs(context)
        val current = sp.getString(KEY_INSTALL_ID, "").orEmpty()
        if (LogUploadPolicy.validInstallId(current)) return current
        val created = LogUploadPolicy.newInstallId()
        sp.edit().putString(KEY_INSTALL_ID, created).apply()
        return created
    }

    fun lastSummary(context: Context): String {
        val sp = prefs(context)
        val lastAt = sp.getLong(KEY_LAST_AT, 0L)
        val lastId = sp.getString(KEY_LAST_ID, "").orEmpty()
        val lastStatus = sp.getString(KEY_LAST_STATUS, "").orEmpty()
        if (lastAt <= 0L) return "仅点击后上传到服务端，默认保留 90 天（本机 UID：${DeviceUid.get(context)}）"
        val timeText = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(lastAt))
        return if (lastId.isNotEmpty()) {
            "上次上传成功 · $timeText · 编号 $lastId"
        } else if (lastStatus.isNotEmpty()) {
            "$lastStatus（$timeText）"
        } else {
            "仅点击后上传到服务端，默认保留 90 天"
        }
    }

    /** 在后台线程调用。 */
    fun upload(context: Context, note: String): Result {
        val app = context.applicationContext
        var tempArchive: File? = null
        try {
            val cleanNote = LogUploadPolicy.sanitizeNote(note)
            if (!LogUploadPolicy.validIssueDescription(cleanNote)) {
                return Result(ok = false, message = "请填写至少 4 个字符的问题现象")
            }
            val appVersion = AppUpdateManager.installedVersionName(app)
            val versionCode = AppUpdateManager.installedVersionCode(app)
            val tag = LogUploadPolicy.archiveVersionTag(appVersion, versionCode.toLong())
            tempArchive = File.createTempFile("carspeed-upload-$tag-", ".zip", app.cacheDir)
            AppDiagnosticLog.exportZipArchive(app, tempArchive, cleanNote)

            val bytes = tempArchive.readBytes()
            LogUploadPolicy.validateArchive(bytes)
            val sha256 = sha256Hex(bytes)
            val deviceUid = DeviceUid.get(app)
            val json = LogUploadPolicy.buildRequestJson(
                installId = installId(app),
                deviceUid = deviceUid,
                note = cleanNote,
                appVersion = appVersion,
                versionCode = versionCode,
                androidRelease = Build.VERSION.RELEASE ?: "unknown",
                brand = Build.BRAND ?: "unknown",
                model = Build.MODEL ?: "unknown",
                archiveName = "CarSpeed-logs-$tag.zip",
                archive = bytes,
                archiveSha256 = sha256
            )
            val body = json.toByteArray(Charsets.UTF_8)

            var connection: HttpURLConnection? = null
            try {
                connection = (URL(LogUploadPolicy.ENDPOINT).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "CarSpeed/$appVersion")
                    setFixedLengthStreamingMode(body.size)
                }
                connection.outputStream.use { output: OutputStream -> output.write(body) }
                val status = connection.responseCode
                val responseText = runCatching {
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                val parsed = runCatching {
                    if (responseText.isBlank()) JSONObject() else JSONObject(responseText)
                }.getOrDefault(JSONObject())

                if (status in 200..299 && parsed.optBoolean("ok", false)) {
                    val logId = parsed.optString("logId", "")
                    val returnedUid = parsed.optString("deviceUid", deviceUid)
                    val retention = parsed.optInt("retentionDays", 90)
                    val msg = "日志已直接上传到服务器\n版本：v$appVersion ($versionCode)\nUID：$returnedUid\n编号：$logId\n服务端保留 $retention 天"
                    saveSuccess(app, logId, msg)
                    AppDiagnosticLog.log(app, "Upload", "UPLOAD_SENT id=$logId uid=$returnedUid bytes=${bytes.size}")
                    return Result(ok = true, logId = logId, deviceUid = returnedUid, message = msg, httpStatus = status)
                }
                val code = parsed.optString("code", "HTTP_$status")
                val serverMsg = parsed.optString("message", "上传失败")
                val friendly = friendlyError(status, code, serverMsg)
                saveFailure(app, friendly)
                AppDiagnosticLog.log(app, "Upload", "UPLOAD_REJECTED http=$status code=$code bytes=${bytes.size}")
                return Result(ok = false, message = friendly, httpStatus = status)
            } finally {
                connection?.disconnect()
            }
        } catch (invalid: IllegalArgumentException) {
            val msg = invalid.message ?: "日志参数无效"
            saveFailure(app, msg)
            return Result(ok = false, message = msg)
        } catch (error: Throwable) {
            AppDiagnosticLog.log(app, "Upload", "UPLOAD_FAILED", error)
            val msg = "网络或服务暂不可用：${error.message ?: error.javaClass.simpleName}"
            saveFailure(app, "上次上传失败：网络或服务暂不可用")
            return Result(ok = false, message = msg)
        } finally {
            runCatching { tempArchive?.delete() }
        }
    }

    private fun friendlyError(status: Int, code: String, serverMessage: String): String = when {
        status == 429 -> "今天上传次数过多，请明天再试"
        status == 413 -> "日志包超过服务端限制（1.8 MB）"
        status == 401 || status == 403 -> "上传服务拒绝请求"
        status >= 500 -> "上传服务暂不可用（HTTP $status），请稍后重试"
        else -> "上传失败：$serverMessage ($code)"
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun saveSuccess(context: Context, logId: String, message: String) {
        prefs(context).edit()
            .putString(KEY_LAST_ID, logId)
            .putLong(KEY_LAST_AT, System.currentTimeMillis())
            .putString(KEY_LAST_STATUS, message)
            .apply()
    }

    private fun saveFailure(context: Context, message: String) {
        prefs(context).edit()
            .remove(KEY_LAST_ID)
            .putLong(KEY_LAST_AT, System.currentTimeMillis())
            .putString(KEY_LAST_STATUS, message)
            .apply()
    }

    private fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { b -> String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF) }
    }
}

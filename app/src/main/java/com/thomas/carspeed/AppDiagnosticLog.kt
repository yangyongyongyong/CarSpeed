package com.thomas.carspeed

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 轻量级本地诊断日志与崩溃捕获：
 * - 捕获未处理异常并同步写入 `files/diagnostics/last_crash.txt`；
 * - 记录关键运行节点（查路线、地图初始化、高德/百度接口、自动更新）到滚动日志文件；
 * - 支持一键复制脱敏诊断报告或通过系统分享导出完整日志文件，方便排查真机问题。
 */
object AppDiagnosticLog {
    private const val TAG = "CarSpeedDiag"
    private const val DIR_NAME = "diagnostics"
    private const val CRASH_FILE = "last_crash.txt"
    private const val EVENTS_FILE = "app_events.log"
    private const val MAX_EVENTS_BYTES = 256 * 1024L
    private const val MAX_EXPORT_TAIL_LINES = 200

    private val lock = Any()
    @Volatile private var handlerInstalled = false

    fun installUncaughtHandler(context: Context) {
        if (handlerInstalled) return
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { recordCrash(appContext, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
        handlerInstalled = true
    }

    fun log(context: Context?, tag: String, message: String, error: Throwable? = null) {
        if (error != null) {
            Log.w(TAG, "[$tag] $message", error)
        } else {
            Log.i(TAG, "[$tag] $message")
        }
        val appContext = context?.applicationContext ?: return
        val line = buildString {
            append(timestamp())
            append(" pid=").append(Process.myPid())
            append(" [").append(tag).append("] ")
            append(message)
            if (error != null) {
                append('\n')
                append(stackTraceText(error))
            }
        }
        synchronized(lock) {
            val file = File(diagDir(appContext), EVENTS_FILE)
            trimIfOversized(file, MAX_EVENTS_BYTES)
            runCatching { file.appendText(line + "\n", Charsets.UTF_8) }
        }
    }

    fun recordCrash(context: Context, thread: Thread, throwable: Throwable) {
        val appContext = context.applicationContext
        val content = buildString {
            appendLine("时间：${timestamp()}")
            appendLine("线程：${thread.name}")
            appendLine("版本：v${AppUpdateManager.installedVersionName(appContext)} (${AppUpdateManager.installedVersionCode(appContext)})")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})")
            appendLine()
            append(stackTraceText(throwable))
        }
        synchronized(lock) {
            runCatching {
                File(diagDir(appContext), CRASH_FILE).writeText(content, Charsets.UTF_8)
                val events = File(diagDir(appContext), EVENTS_FILE)
                trimIfOversized(events, MAX_EVENTS_BYTES)
                events.appendText("${timestamp()} [CRASH] ${throwable.javaClass.simpleName}: ${throwable.message}\n", Charsets.UTF_8)
            }
        }
    }

    fun hasCrashLog(context: Context): Boolean {
        return File(diagDir(context.applicationContext), CRASH_FILE).let { it.isFile && it.length() > 0L }
    }

    fun readLastCrash(context: Context): String {
        val file = File(diagDir(context.applicationContext), CRASH_FILE)
        return if (file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else ""
    }

    fun summary(context: Context): String {
        val appContext = context.applicationContext
        val crash = File(diagDir(appContext), CRASH_FILE)
        val events = File(diagDir(appContext), EVENTS_FILE)
        return if (crash.isFile && crash.length() > 0L) {
            val firstLine = runCatching {
                crash.readLines(Charsets.UTF_8).firstOrNull { it.contains("Exception") || it.contains("Error") }
            }.getOrNull()
            "检测到上次异常退出记录${if (!firstLine.isNullOrBlank()) "：$firstLine" else ""}，建议导出或复制报告排查。"
        } else if (events.isFile && events.length() > 0L) {
            val kb = (events.length() / 1024L).coerceAtLeast(1L)
            "运行正常，暂未检测到崩溃记录（已记录诊断日志约 ${kb} KB）。"
        } else {
            "运行正常，暂未检测到崩溃或诊断日志。"
        }
    }

    fun buildReport(context: Context): String {
        val app = context.applicationContext
        val mapConfig = MapProviderSettings.load(app)
        val bundledKey = MapProviderSettings.bundledAmapKey(app)
        val effectiveAmap = MapProviderSettings.effectiveAmapKey(app)
        val sha1 = MapProviderSettings.appSigningSha1(app) ?: "未知"
        val updateSnap = AppUpdateManager.snapshot(app)
        val radarState = RadarAlertController.currentState()
        val planned = PlannedRouteStore.load(app)
        val crashText = readLastCrash(app)
        val exitHistory = readProcessExitHistory(app)
        val eventsTail = readEventsTail(app, MAX_EXPORT_TAIL_LINES)
        val radarTraceTail = readRadarTraceTail(app, 30)

        return formatReport(
            versionName = AppUpdateManager.installedVersionName(app),
            versionCode = AppUpdateManager.installedVersionCode(app),
            packageName = app.packageName,
            sha1 = sha1,
            deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            privacyAgreed = PrivacyConsent.isAgreed(app),
            providerMode = mapConfig.providerMode.id,
            amapOverrideMasked = MapProviderSettings.maskKey(mapConfig.amapApiKey),
            amapBundledMasked = MapProviderSettings.maskKey(bundledKey),
            amapEffectiveReady = MapProviderSettings.isValidAmapKey(effectiveAmap),
            baiduAkMasked = MapProviderSettings.maskKey(mapConfig.baiduAk),
            baiduSkConfigured = mapConfig.baiduSk.isNotBlank(),
            radarActive = radarState.active,
            plannedRouteSummary = planned?.let { "${it.endName} (${it.routes.size}条路线)" } ?: "无",
            updateStatus = updateSnap.status.replace('\n', ' '),
            lastCrash = crashText,
            exitHistory = exitHistory,
            recentEvents = eventsTail,
            radarTraceTail = radarTraceTail
        )
    }

    internal fun formatReport(
        versionName: String,
        versionCode: Int,
        packageName: String,
        sha1: String,
        deviceInfo: String,
        privacyAgreed: Boolean,
        providerMode: String,
        amapOverrideMasked: String,
        amapBundledMasked: String,
        amapEffectiveReady: Boolean,
        baiduAkMasked: String,
        baiduSkConfigured: Boolean,
        radarActive: Boolean,
        plannedRouteSummary: String,
        updateStatus: String,
        lastCrash: String,
        exitHistory: String = "",
        recentEvents: List<String>,
        radarTraceTail: List<String>
    ): String {
        return buildString {
            appendLine("=== CarSpeed 诊断日志报告 ===")
            appendLine("生成时间：${timestamp()}")
            appendLine("版本：v$versionName ($versionCode)")
            appendLine("包名：$packageName")
            appendLine("签名 SHA1：$sha1")
            appendLine("设备：$deviceInfo")
            appendLine("隐私协议已同意：$privacyAgreed")
            appendLine("地图接口模式：$providerMode")
            appendLine("高德 Key（自定义/内置/就绪）：$amapOverrideMasked / $amapBundledMasked / $amapEffectiveReady")
            appendLine("百度 AK / SK：$baiduAkMasked / ${if (baiduSkConfigured) "已配置" else "未配置"}")
            appendLine("测速雷达服务运行中：$radarActive")
            appendLine("规划路线：$plannedRouteSummary")
            appendLine("更新状态：$updateStatus")
            appendLine()
            appendLine("--- 最近崩溃记录 ---")
            appendLine(lastCrash.ifBlank { "（无）" })
            if (exitHistory.isNotBlank()) {
                appendLine()
                appendLine("--- 系统进程退出记录 (ApplicationExitInfo) ---")
                appendLine(exitHistory)
            }
            appendLine()
            appendLine("--- 最近事件日志（最多 $MAX_EXPORT_TAIL_LINES 行） ---")
            if (recentEvents.isEmpty()) appendLine("（无）") else recentEvents.forEach { appendLine(it) }
            if (radarTraceTail.isNotEmpty()) {
                appendLine()
                appendLine("--- 最近雷达留档 ---")
                radarTraceTail.forEach { appendLine(it) }
            }
        }
    }

    fun copyReportToClipboard(context: Context): Boolean {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("carspeed-diagnostics", buildReport(context)))
        return true
    }

    fun shareReportFile(context: Context): Intent? {
        val app = context.applicationContext
        val exportDir = File(app.cacheDir, DIR_NAME).apply { mkdirs() }
        cleanupOldExports(exportDir)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val outFile = File(exportDir, "carspeed-diagnostics-$stamp.txt")
        return runCatching {
            outFile.writeText(buildReport(app), Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", outFile)
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "CarSpeed 诊断日志 v${AppUpdateManager.installedVersionName(app)}")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }.getOrNull()
    }

    fun exportZipArchive(context: Context, targetFile: File, note: String = "") {
        val app = context.applicationContext
        val versionName = AppUpdateManager.installedVersionName(app)
        val versionCode = AppUpdateManager.installedVersionCode(app)
        val deviceUid = DeviceUid.get(app)
        val sha1 = MapProviderSettings.appSigningSha1(app) ?: "未知"
        val report = buildReport(app)
        val crash = readLastCrash(app)
        val exitTraces = readProcessExitTraces(app)
        val eventsFile = File(diagDir(app), EVENTS_FILE)
        val eventsText = if (eventsFile.isFile) {
            runCatching { eventsFile.readText(Charsets.UTF_8) }.getOrDefault("")
                .let { if (it.length > 400_000) it.takeLast(400_000) else it }
        } else {
            ""
        }
        val radarFile = File(app.filesDir, "radar-alert-log.txt")
        val radarText = if (radarFile.isFile) {
            runCatching { radarFile.readText(Charsets.UTF_8) }.getOrDefault("")
                .let { if (it.length > 400_000) it.takeLast(400_000) else it }
        } else {
            ""
        }
        val buildInfo = buildString {
            appendLine("app_version=v$versionName ($versionCode)")
            appendLine("version_name=$versionName")
            appendLine("version_code=$versionCode")
            appendLine("package_name=${app.packageName}")
            appendLine("signing_sha1=$sha1")
            appendLine("device_uid=$deviceUid")
            appendLine("manufacturer=${Build.MANUFACTURER}")
            appendLine("brand=${Build.BRAND}")
            appendLine("model=${Build.MODEL}")
            appendLine("android_release=${Build.VERSION.RELEASE}")
            appendLine("sdk_int=${Build.VERSION.SDK_INT}")
            appendLine("exported_at=${timestamp()}")
        }
        val summary = buildString {
            appendLine("app_version=v$versionName ($versionCode)")
            appendLine("device_uid=$deviceUid")
            if (note.isNotBlank()) appendLine("user_note=$note")
            appendLine("summary=${summary(app)}")
        }
        ZipOutputStream(BufferedOutputStream(FileOutputStream(targetFile))).use { zos ->
            writeZipEntry(zos, "summary.txt", summary)
            writeZipEntry(zos, "build_info.txt", buildInfo)
            writeZipEntry(zos, "diagnostics_report.txt", report)
            if (crash.isNotBlank()) writeZipEntry(zos, "last_crash.txt", crash)
            if (exitTraces.isNotBlank()) writeZipEntry(zos, "exit_traces.txt", exitTraces)
            if (eventsText.isNotBlank()) writeZipEntry(zos, "app_events.log", eventsText)
            if (radarText.isNotBlank()) writeZipEntry(zos, "radar_alert_log.txt", radarText)
        }
    }

    private fun writeZipEntry(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    fun clearLogs(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            File(diagDir(app), CRASH_FILE).delete()
            File(diagDir(app), EVENTS_FILE).delete()
        }
    }

    private fun readProcessExitHistory(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching ""
            val list = am.getHistoricalProcessExitReasons(context.packageName, 0, 8)
            if (list.isEmpty()) return@runCatching "（无历史退出记录）"
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            list.joinToString("\n") { info ->
                val time = fmt.format(Date(info.timestamp))
                val reason = exitReasonName(info.reason)
                val desc = info.description?.replace('\n', ' ')?.take(200).orEmpty()
                "$time pid=${info.pid} reason=$reason(${info.reason}) status=${info.status} importance=${info.importance} desc=$desc"
            }
        }.getOrDefault("")
    }

    private fun readProcessExitTraces(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching ""
            val list = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            buildString {
                list.forEach { info ->
                    val time = fmt.format(Date(info.timestamp))
                    appendLine("=== $time pid=${info.pid} reason=${exitReasonName(info.reason)}(${info.reason}) status=${info.status} ===")
                    if (!info.description.isNullOrBlank()) appendLine("desc=${info.description}")
                    val trace = runCatching {
                        info.traceInputStream?.use { stream ->
                            val buf = ByteArray(24 * 1024)
                            val read = stream.read(buf)
                            if (read > 0) String(buf, 0, read, Charsets.UTF_8) else ""
                        }.orEmpty()
                    }.getOrDefault("")
                    if (trace.isNotBlank()) appendLine(trace)
                    appendLine()
                }
            }.trim()
        }.getOrDefault("")
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "CODE_$reason"
    }

    private fun readEventsTail(context: Context, maxLines: Int): List<String> {
        val file = File(diagDir(context), EVENTS_FILE)
        if (!file.isFile) return emptyList()
        return runCatching { file.readLines(Charsets.UTF_8).takeLast(maxLines) }.getOrDefault(emptyList())
    }

    private fun readRadarTraceTail(context: Context, maxLines: Int): List<String> {
        val file = File(context.filesDir, "radar-alert-log.txt")
        if (!file.isFile) return emptyList()
        return runCatching { file.readLines(Charsets.UTF_8).takeLast(maxLines) }.getOrDefault(emptyList())
    }

    private fun trimIfOversized(file: File, maxBytes: Long) {
        if (!file.isFile || file.length() <= maxBytes) return
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        val kept = lines.takeLast((lines.size / 2).coerceAtLeast(1))
        runCatching { file.writeText(kept.joinToString("\n") + "\n", Charsets.UTF_8) }
    }

    private fun cleanupOldExports(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
        files.drop(5).forEach { runCatching { it.delete() } }
    }

    private fun diagDir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun stackTraceText(error: Throwable): String {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
}

package com.thomas.carspeed

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.TreeSet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GitHub Releases 自动检查、下载、SHA-256 与签名一致校验、拉起系统安装器。
 */
object AppUpdateManager {
    private const val TAG = "CarSpeedUpdate"
    private const val PREFS = "app_update_prefs"
    private const val UPDATE_DIR = "updates"
    private const val KEY_AUTO_ENABLED = "auto_enabled"
    private const val KEY_LAST_ATTEMPT_MS = "last_attempt_ms"
    private const val KEY_LAST_SUCCESS_MS = "last_success_ms"
    private const val KEY_STATUS = "status"
    private const val KEY_DOWNLOADED_PATH = "downloaded_path"
    private const val KEY_DOWNLOADED_CODE = "downloaded_code"
    private const val KEY_DOWNLOADED_NAME = "downloaded_name"
    private const val KEY_DOWNLOADED_DIGEST = "downloaded_digest"
    private const val CHANNEL_ID = "app_update_channel"
    private const val NOTIFICATION_ID = 5028

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "carspeed-update").apply { isDaemon = true }
    }
    private val busy = AtomicBoolean(false)
    @Volatile private var checking = false
    @Volatile private var downloading = false
    @Volatile private var runtimeStatus = ""

    data class Snapshot(
        val autoEnabled: Boolean,
        val checking: Boolean,
        val downloading: Boolean,
        val updateReady: Boolean,
        val downloadedVersionCode: Int,
        val downloadedVersionName: String,
        val lastCheckAtMs: Long,
        val status: String
    )

    private class UpdateException(message: String, cause: Throwable? = null) : Exception(message, cause)

    fun isAutoEnabled(context: Context?): Boolean {
        return context != null && prefs(context).getBoolean(KEY_AUTO_ENABLED, true)
    }

    fun setAutoEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_ENABLED, enabled).apply()
        setStatus(
            context,
            if (enabled) "自动检查已开启，有新版本时会自动下载"
            else "自动检查已关闭，仍可手动检查更新"
        )
    }

    fun snapshot(context: Context): Snapshot {
        val app = context.applicationContext
        val auto = isAutoEnabled(app)
        val downloaded = downloadedFile(app)
        val downloadedCode = prefs(app).getInt(KEY_DOWNLOADED_CODE, 0)
        val downloadedName = prefs(app).getString(KEY_DOWNLOADED_NAME, "").orEmpty()
        val installedCode = installedVersionCode(app)
        val ready = downloaded != null && downloaded.isFile && downloadedCode > installedCode
        val status = if (downloadedCode > 0 && downloadedCode <= installedCode) {
            "已是最新版本 v${installedVersionName(app)}（构建 $installedCode）\n" +
                if (auto) "自动检查：每 1 小时" else "自动检查：关闭"
        } else {
            statusText(app, ready, downloadedName, downloadedCode)
        }
        val last = prefs(app).getLong(KEY_LAST_ATTEMPT_MS, 0L)
        return Snapshot(
            autoEnabled = auto,
            checking = checking,
            downloading = downloading,
            updateReady = ready,
            downloadedVersionCode = downloadedCode,
            downloadedVersionName = downloadedName,
            lastCheckAtMs = last,
            status = status
        )
    }

    fun maybeAutoCheck(context: Context) {
        val app = context.applicationContext
        if (!isAutoEnabled(app)) return
        val now = System.currentTimeMillis()
        val last = prefs(app).getLong(KEY_LAST_ATTEMPT_MS, 0L)
        if (!AppUpdatePolicy.isCheckDue(now, last, true)) return
        if (!hasNetwork(app)) return
        startCheck(app, manual = false)
    }

    fun checkNow(context: Context, manual: Boolean = true): Boolean {
        val app = context.applicationContext
        if (!hasNetwork(app)) {
            setStatus(app, "当前没有可用网络，无法检查更新")
            return false
        }
        return startCheck(app, manual)
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) true
        else context.packageManager.canRequestPackageInstalls()
    }

    fun installPermissionIntent(context: Context): Intent {
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }

    fun openInstaller(context: Context): Boolean {
        val snap = snapshot(context)
        if (!snap.updateReady || !canInstallPackages(context)) return false
        val app = context.applicationContext
        val apk = downloadedFile(app) ?: return false
        if (!apk.isFile) return false
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            clipData = ClipData.newRawUri("update.apk", uri)
        }
        return runCatching {
            app.startActivity(intent)
            clearNotification(app)
            true
        }.getOrElse { error ->
            Log.w(TAG, "openInstaller failed", error)
            false
        }
    }

    private fun startCheck(app: Context, manual: Boolean): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        checking = true
        downloading = false
        val now = System.currentTimeMillis()
        prefs(app).edit().putLong(KEY_LAST_ATTEMPT_MS, now).apply()
        setStatus(app, if (manual) "正在检查 GitHub Release 新版本…" else "正在自动检查新版本…")
        executor.execute { runCheck(app) }
        return true
    }

    private fun runCheck(app: Context) {
        try {
            val plan = fetchLatestPlan(app)
            val latest = plan.universal
            val installedCode = installedVersionCode(app)
            if (!AppUpdatePolicy.isNewer(latest.versionCode, installedCode)) {
                clearDownloaded(app)
                clearNotification(app)
                setStatus(app, "已是最新版本：v${installedVersionName(app)}（构建 $installedCode）")
                prefs(app).edit().putLong(KEY_LAST_SUCCESS_MS, System.currentTimeMillis()).apply()
                return
            }

            val existing = downloadedFile(app)
            val existingCode = prefs(app).getInt(KEY_DOWNLOADED_CODE, 0)
            if (existing != null && existing.isFile && existingCode == latest.versionCode) {
                setStatus(app, "v${latest.versionName}（构建 ${latest.versionCode}）已下载，点击安装")
                showUpdateNotification(app, latest.versionName, latest.versionCode)
                return
            }

            downloading = true
            var chosenAsset = AppUpdatePolicy.selectFullAsset(plan, Build.SUPPORTED_ABIS)
            var target = tryIncrementalUpdate(app, plan, installedCode)?.let { (patchedFile, patchedAsset) ->
                chosenAsset = patchedAsset
                patchedFile
            }
            var usedIncremental = target != null
            if (target == null) {
                val sizeMb = String.format(Locale.US, "%.1f MB", chosenAsset.size / (1024.0 * 1024.0))
                setStatus(app, "发现新版本 v${chosenAsset.versionName}，正在下载安装包（约 $sizeMb）…")
                target = downloadAsset(app, chosenAsset)
            }
            downloading = false
            verifyDownloadedApk(app, target, chosenAsset)
            prefs(app).edit()
                .putString(KEY_DOWNLOADED_PATH, target.absolutePath)
                .putInt(KEY_DOWNLOADED_CODE, chosenAsset.versionCode)
                .putString(KEY_DOWNLOADED_NAME, chosenAsset.versionName)
                .putString(KEY_DOWNLOADED_DIGEST, chosenAsset.digest)
                .putLong(KEY_LAST_SUCCESS_MS, System.currentTimeMillis())
                .apply()
            cleanupOldDownloads(app, target)
            val modeText = if (usedIncremental) "增量合成完成" else "已下载完成"
            setStatus(app, "v${chosenAsset.versionName} $modeText，点击“安装新版本”确认安装")
            showUpdateNotification(app, chosenAsset.versionName, chosenAsset.versionCode)
        } catch (error: Throwable) {
            downloading = false
            val msg = error.message?.takeIf { it.isNotBlank() } ?: "检查更新失败"
            setStatus(app, msg)
            Log.w(TAG, msg, error)
            AppDiagnosticLog.log(app, "Update", msg, error)
        } finally {
            checking = false
            downloading = false
            busy.set(false)
        }
    }

    private fun tryIncrementalUpdate(
        app: Context,
        plan: AppUpdatePolicy.UpdatePlan,
        installedCode: Int
    ): Pair<File, AppUpdatePolicy.Asset>? {
        if (plan.patches.isEmpty()) return null
        val sourcePath = app.applicationInfo?.sourceDir ?: return null
        val installedApk = File(sourcePath)
        if (!installedApk.isFile) return null
        val installedSha = runCatching { ApkPatchApplier.sha256File(installedApk) }.getOrNull() ?: return null
        val patch = AppUpdatePolicy.selectPatch(plan, installedCode, installedSha, Build.SUPPORTED_ABIS) ?: return null

        val dir = updateDir(app)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val safeApkName = AppUpdatePolicy.safeFileName(patch.targetAsset.name)
        val targetApk = File(dir, safeApkName)
        val partApk = File(dir, "$safeApkName.patchpart")
        val patchFile = File(dir, patch.patchName)
        return try {
            val patchMb = String.format(Locale.US, "%.1f MB", patch.patchSize / (1024.0 * 1024.0))
            setStatus(app, "发现新版本 v${patch.targetAsset.versionName}，正在下载增量补丁（约 $patchMb）…")
            downloadBinaryToFile(
                app = app,
                urlString = patch.patchUrl,
                expectedSize = patch.patchSize,
                expectedDigest = patch.patchSha256,
                maxBytes = AppUpdatePolicy.MAX_PATCH_BYTES,
                outFile = patchFile,
                label = "增量补丁"
            )
            setStatus(app, "正在合成 v${patch.targetAsset.versionName} 安装包…")
            if (partApk.exists()) partApk.delete()
            ApkPatchApplier.apply(
                oldApk = installedApk,
                patchFile = patchFile,
                outApk = partApk,
                expectedNewSha256 = patch.targetAsset.digest
            )
            verifyDownloadedApk(app, partApk, patch.targetAsset)
            if (targetApk.exists() && !targetApk.delete()) {
                throw UpdateException("无法覆盖旧的更新包")
            }
            if (!partApk.renameTo(targetApk)) {
                throw UpdateException("保存合成安装包失败")
            }
            AppDiagnosticLog.log(app, "Update", "incremental update ok patch=${patch.patchName} bytes=${patch.patchSize}")
            targetApk to patch.targetAsset
        } catch (error: Throwable) {
            AppDiagnosticLog.log(app, "Update", "incremental update fallback to full", error)
            runCatching { partApk.delete() }
            null
        } finally {
            runCatching { patchFile.delete() }
        }
    }

    private fun downloadBinaryToFile(
        app: Context,
        urlString: String,
        expectedSize: Long,
        expectedDigest: String,
        maxBytes: Long,
        outFile: File,
        label: String
    ) {
        if (expectedSize > maxBytes) throw UpdateException("${label}超过大小限制")
        if (outFile.exists() && !outFile.delete()) throw UpdateException("无法清理旧的${label}缓存")
        var connection: HttpURLConnection? = null
        var total = 0L
        val sha256 = MessageDigest.getInstance("SHA-256")
        try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "CarSpeed/${installedVersionName(app)}")
            }
            val code = connection.responseCode
            if (code != 200) throw UpdateException("${label}下载失败：HTTP $code")
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(outFile)).use { output ->
                    val buffer = ByteArray(32_768)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > maxBytes) throw UpdateException("${label}大小超出限制，已中止")
                        output.write(buffer, 0, count)
                        sha256.update(buffer, 0, count)
                    }
                }
            }
            if (expectedSize > 0L && total != expectedSize) {
                throw UpdateException("${label}大小不一致：期望 $expectedSize，实际 $total")
            }
            val actualDigest = toHex(sha256.digest())
            if (!AppUpdatePolicy.digestMatches(expectedDigest, actualDigest)) {
                throw UpdateException("${label} SHA-256 校验失败")
            }
        } catch (error: Throwable) {
            runCatching { outFile.delete() }
            if (error is UpdateException) throw error
            throw UpdateException("${label}下载失败：${error.message ?: error.javaClass.simpleName}", error)
        } finally {
            connection?.disconnect()
        }
    }

    private fun fetchLatestPlan(app: Context): AppUpdatePolicy.UpdatePlan {
        var primaryError: UpdateException? = null
        try {
            val body = httpGetText(app, AppUpdatePolicy.GITHUB_MANIFEST_URL, "application/json")
            val parsed = AppUpdatePolicy.parseUpdatePlan(body)
            if (parsed != null) return parsed
            primaryError = UpdateException("update.json 格式或版本号无效")
        } catch (error: UpdateException) {
            primaryError = error
        }

        try {
            val apiBody = httpGetText(app, AppUpdatePolicy.GITHUB_API_LATEST_URL, "application/vnd.github+json")
            val parsed = AppUpdatePolicy.parseGithubReleaseApi(apiBody)
            if (parsed != null) return AppUpdatePolicy.UpdatePlan(universal = parsed)
        } catch (_: UpdateException) {
            // 保留主清单的错误提示即可
        }

        throw primaryError
    }

    private fun httpGetText(app: Context, urlString: String, accept: String): String {
        if (!AppUpdatePolicy.isAllowedManifestUrl(urlString)) {
            throw UpdateException("不支持的更新地址")
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "CarSpeed/${installedVersionName(app)}")
            }
            val code = connection.responseCode
            if (code == 404) throw UpdateException("更新源尚未发布新版清单")
            if (code != 200) throw UpdateException("更新源返回 HTTP $code")
            return readText(connection.inputStream, 2 * 1024 * 1024)
        } catch (error: UpdateException) {
            throw error
        } catch (error: Throwable) {
            throw UpdateException("检查更新失败：${error.message ?: error.javaClass.simpleName}", error)
        } finally {
            connection?.disconnect()
        }
    }

    private fun downloadAsset(app: Context, asset: AppUpdatePolicy.Asset): File {
        if (asset.size > AppUpdatePolicy.MAX_APK_BYTES) {
            throw UpdateException("安装包超过 300 MiB，已拒绝下载")
        }
        val dir = updateDir(app)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw UpdateException("无法创建更新缓存目录")
        }
        val safeName = AppUpdatePolicy.safeFileName(asset.name)
        val target = File(dir, safeName)
        val part = File(dir, "$safeName.part")
        if (part.exists() && !part.delete()) {
            throw UpdateException("无法清理旧的临时更新文件")
        }
        var connection: HttpURLConnection? = null
        var total = 0L
        val sha256 = MessageDigest.getInstance("SHA-256")
        try {
            connection = (URL(asset.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "CarSpeed/${installedVersionName(app)}")
            }
            val code = connection.responseCode
            if (code != 200) throw UpdateException("安装包下载失败：HTTP $code")
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(part)).use { output ->
                    val buffer = ByteArray(32_768)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > AppUpdatePolicy.MAX_APK_BYTES) {
                            throw UpdateException("下载大小超出限制，已中止")
                        }
                        output.write(buffer, 0, count)
                        sha256.update(buffer, 0, count)
                    }
                }
            }
            if (asset.size > 0L && total != asset.size) {
                throw UpdateException("安装包大小不一致：期望 ${asset.size}，实际 $total")
            }
            val actualDigest = toHex(sha256.digest())
            if (!AppUpdatePolicy.digestMatches(asset.digest, actualDigest)) {
                throw UpdateException("安装包 SHA-256 校验失败")
            }
            if (target.exists() && !target.delete()) {
                throw UpdateException("无法覆盖旧的更新包")
            }
            if (!part.renameTo(target)) {
                throw UpdateException("保存更新包失败")
            }
            return target
        } catch (error: UpdateException) {
            if (part.exists()) part.delete()
            throw error
        } catch (error: Throwable) {
            if (part.exists()) part.delete()
            throw UpdateException("下载更新失败：${error.message ?: error.javaClass.simpleName}", error)
        } finally {
            connection?.disconnect()
        }
    }

    private fun verifyDownloadedApk(app: Context, file: File, asset: AppUpdatePolicy.Asset) {
        val pm = app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val installed = runCatching { pm.getPackageInfo(app.packageName, flags) }.getOrNull()
            ?: throw UpdateException("无法读取当前应用签名信息")
        val archive = runCatching { pm.getPackageArchiveInfo(file.absolutePath, flags) }.getOrNull()
            ?: throw UpdateException("下载的文件不是有效 APK")
        if (archive.packageName != app.packageName) {
            throw UpdateException("更新包包名不一致，已拒绝安装")
        }
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archive.versionCode.toLong()
        }
        if (archiveCode != asset.versionCode.toLong()) {
            throw UpdateException("更新包构建号与清单不一致")
        }
        val installedSigners = signerDigest(installed)
        val archiveSigners = signerDigest(archive)
        if (installedSigners.isEmpty() || installedSigners != archiveSigners) {
            throw UpdateException("更新包签名与当前应用不一致，已拒绝安装")
        }
    }

    private fun signerDigest(info: PackageInfo): String {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return ""
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
            else signingInfo.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        if (signatures.isNullOrEmpty()) return ""
        val digests = TreeSet<String>()
        for (sig in signatures) {
            runCatching {
                val hash = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                digests += toHex(hash)
            }
        }
        return digests.joinToString(",")
    }

    private fun showUpdateNotification(app: Context, versionName: String, versionCode: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                app.getString(R.string.update_notif_channel),
                NotificationManager.IMPORTANCE_DEFAULT
            )
            manager.createNotificationChannel(channel)
        }
        val openIntent = PendingIntent.getActivity(
            app,
            0,
            Intent(app, StatusActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(app.getString(R.string.update_notif_title, versionName))
            .setContentText(app.getString(R.string.update_notif_text, versionCode))
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun clearNotification(app: Context) {
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    private fun statusText(
        app: Context,
        ready: Boolean,
        downloadedName: String,
        downloadedCode: Int
    ): String {
        if (checking) return runtimeStatus.ifEmpty { "正在检查新版本…" }
        if (downloading) return runtimeStatus.ifEmpty { "正在下载新版本…" }
        if (ready) {
            return "新版本 v$downloadedName（构建 $downloadedCode）已就绪，点击安装"
        }
        val stored = prefs(app).getString(KEY_STATUS, "").orEmpty()
        val auto = isAutoEnabled(app)
        val schedule = if (auto) "自动检查：每 1 小时" else "自动检查：关闭"
        val base = stored.ifEmpty { "当前版本 v${installedVersionName(app)}（构建 ${installedVersionCode(app)}）" }
        return "$base\n$schedule"
    }

    private fun setStatus(context: Context, status: String) {
        runtimeStatus = status
        prefs(context).edit().putString(KEY_STATUS, status).apply()
    }

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun updateDir(context: Context): File = File(context.cacheDir, UPDATE_DIR)

    private fun downloadedFile(context: Context): File? {
        val path = prefs(context).getString(KEY_DOWNLOADED_PATH, "").orEmpty()
        return path.takeIf { it.isNotEmpty() }?.let(::File)
    }

    private fun clearDownloaded(context: Context) {
        val file = downloadedFile(context)
        if (file != null && file.exists()) file.delete()
        prefs(context).edit()
            .remove(KEY_DOWNLOADED_PATH)
            .remove(KEY_DOWNLOADED_CODE)
            .remove(KEY_DOWNLOADED_NAME)
            .remove(KEY_DOWNLOADED_DIGEST)
            .apply()
    }

    private fun cleanupOldDownloads(context: Context, keep: File) {
        updateDir(context).listFiles()?.forEach { file ->
            if (file.absolutePath != keep.absolutePath) {
                runCatching { file.delete() }
            }
        }
    }

    fun installedVersionCode(context: Context): Int {
        return runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt()
            else @Suppress("DEPRECATION") info.versionCode
        }.getOrDefault(BuildConfig.VERSION_CODE)
    }

    fun installedVersionName(context: Context): String {
        return runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault(BuildConfig.VERSION_NAME).ifEmpty { BuildConfig.VERSION_NAME }
    }

    private fun hasNetwork(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun readText(input: InputStream, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) throw UpdateException("更新清单响应过大")
                output.write(buffer, 0, read)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun toHex(bytes: ByteArray): String {
        return bytes.joinToString("") { byte -> String.format(Locale.US, "%02x", byte) }
    }
}

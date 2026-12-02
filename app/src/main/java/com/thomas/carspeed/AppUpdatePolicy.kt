package com.thomas.carspeed

import org.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern

/** 应用内自动更新的纯规则与清单校验逻辑（不依赖 Android 运行时，便于 JUnit 覆盖）。 */
internal object AppUpdatePolicy {
    const val GITHUB_OWNER = "yangyongyongyong"
    const val GITHUB_REPO = "CarSpeed"
    const val CHECK_INTERVAL_MS = 60L * 60L * 1000L
    const val MAX_APK_BYTES = 300L * 1024L * 1024L
    const val GITHUB_MANIFEST_URL =
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest/download/update.json"
    const val GITHUB_API_LATEST_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val GITHUB_APK_PREFIX =
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/download/"

    private val VERSIONED_APK: Pattern = Pattern.compile(
        "^CarSpeed-v(.+)-(\\d+)\\.apk$",
        Pattern.CASE_INSENSITIVE
    )

    data class Asset(
        val name: String,
        val versionName: String,
        val versionCode: Int,
        val downloadUrl: String,
        val digest: String,
        val size: Long,
        val notes: String = ""
    )

    fun parseAsset(
        name: String?,
        downloadUrl: String?,
        digest: String?,
        size: Long,
        notes: String = ""
    ): Asset? {
        if (name.isNullOrBlank() || downloadUrl.isNullOrBlank()) return null
        val trimmedName = name.trim()
        val matcher = VERSIONED_APK.matcher(trimmedName)
        if (!matcher.matches()) return null
        val versionName = matcher.group(1)?.trim().orEmpty()
        val versionCode = matcher.group(2)?.toIntOrNull() ?: return null
        if (versionName.isEmpty() || versionCode <= 0) return null
        return Asset(
            name = trimmedName,
            versionName = versionName,
            versionCode = versionCode,
            downloadUrl = downloadUrl.trim(),
            digest = digest?.trim().orEmpty(),
            size = size.coerceAtLeast(0L),
            notes = notes.trim()
        )
    }

    fun parseUpdateManifest(body: String): Asset? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val asset = parseAsset(
            name = json.optString("apkName", ""),
            downloadUrl = json.optString("apkUrl", ""),
            digest = json.optString("sha256", ""),
            size = json.optLong("size", 0L),
            notes = json.optString("notes", "")
        ) ?: return null
        val manifestVersion = json.optString("versionName", "").trim()
        val manifestCode = json.optInt("versionCode", 0)
        if (manifestVersion != asset.versionName || manifestCode != asset.versionCode) {
            return null
        }
        return asset.takeIf { isAllowedAssetLocation(it) }
    }

    fun parseGithubReleaseApi(body: String): Asset? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) return null
        val assets = json.optJSONArray("assets") ?: return null
        val notes = json.optString("body", "").trim()
        var best: Asset? = null
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val candidate = parseAsset(
                name = item.optString("name", ""),
                downloadUrl = item.optString("browser_download_url", ""),
                digest = item.optString("digest", ""),
                size = item.optLong("size", 0L),
                notes = notes
            ) ?: continue
            if (isAllowedAssetLocation(candidate)) {
                best = newest(best, candidate)
            }
        }
        return best
    }

    fun isAllowedAssetLocation(asset: Asset?): Boolean {
        if (asset == null) return false
        val expectedGithub = "${GITHUB_APK_PREFIX}v${asset.versionName}/${asset.name}"
        return asset.downloadUrl == expectedGithub
    }

    fun isAllowedManifestUrl(url: String?): Boolean {
        return url == GITHUB_MANIFEST_URL || url == GITHUB_API_LATEST_URL
    }

    fun isNewer(remoteVersionCode: Int, installedVersionCode: Int): Boolean {
        return remoteVersionCode > installedVersionCode
    }

    fun newest(current: Asset?, candidate: Asset?): Asset? {
        if (current == null) return candidate
        if (candidate == null) return current
        return if (candidate.versionCode > current.versionCode) candidate else current
    }

    fun isCheckDue(nowWallMs: Long, lastAttemptWallMs: Long, autoEnabled: Boolean): Boolean {
        if (!autoEnabled || nowWallMs <= 0L) return false
        if (lastAttemptWallMs <= 0L || nowWallMs < lastAttemptWallMs) return true
        return nowWallMs - lastAttemptWallMs >= CHECK_INTERVAL_MS
    }

    fun safeFileName(input: String?): String {
        if (input.isNullOrBlank()) return "CarSpeed-update.apk"
        var name = input.trim()
        val slash = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\'))
        if (slash >= 0) name = name.substring(slash + 1)
        name = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (name.isEmpty()) name = "CarSpeed-update.apk"
        if (!name.lowercase(Locale.ROOT).endsWith(".apk")) name += ".apk"
        return if (name.length > 120) name.substring(name.length - 120) else name
    }

    fun digestMatches(expected: String?, actual: String?): Boolean {
        if (actual.isNullOrBlank()) return false
        if (expected.isNullOrBlank()) return true
        var normalized = expected.trim()
        if (normalized.regionMatches(0, "sha256:", 0, 7, ignoreCase = true)) {
            normalized = normalized.substring(7)
        }
        return normalized.equals(actual.trim(), ignoreCase = true)
    }
}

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
    const val MAX_PATCH_BYTES = 80L * 1024L * 1024L
    const val GITHUB_MANIFEST_URL =
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest/download/update.json"
    const val GITHUB_API_LATEST_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val GITHUB_APK_PREFIX =
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/download/"

    private val VERSIONED_APK: Pattern = Pattern.compile(
        "^CarSpeed-v(.+)-(\\d+)(?:-arm64)?\\.apk$",
        Pattern.CASE_INSENSITIVE
    )
    private val PATCH_FILE: Pattern = Pattern.compile(
        "^[A-Za-z0-9._-]+\\.cpatch$"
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

    data class PatchAsset(
        val fromVersionCode: Int,
        val fromSha256: String,
        val target: String,
        val patchName: String,
        val patchUrl: String,
        val patchSha256: String,
        val patchSize: Long,
        val targetAsset: Asset
    )

    data class UpdatePlan(
        val universal: Asset,
        val arm64: Asset? = null,
        val patches: List<PatchAsset> = emptyList()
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

    fun parseUpdateManifest(body: String): Asset? = parseUpdatePlan(body)?.universal

    fun parseUpdatePlan(body: String): UpdatePlan? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val universal = parseAsset(
            name = json.optString("apkName", ""),
            downloadUrl = json.optString("apkUrl", ""),
            digest = json.optString("sha256", ""),
            size = json.optLong("size", 0L),
            notes = json.optString("notes", "")
        ) ?: return null
        val manifestVersion = json.optString("versionName", "").trim()
        val manifestCode = json.optInt("versionCode", 0)
        if (manifestVersion != universal.versionName || manifestCode != universal.versionCode) {
            return null
        }
        if (!isAllowedAssetLocation(universal)) return null

        val arm64Obj = json.optJSONObject("arm64")
        val arm64 = arm64Obj?.let { obj ->
            parseAsset(
                name = obj.optString("apkName", ""),
                downloadUrl = obj.optString("apkUrl", ""),
                digest = obj.optString("sha256", ""),
                size = obj.optLong("size", 0L),
                notes = universal.notes
            )?.takeIf {
                it.versionName == universal.versionName &&
                    it.versionCode == universal.versionCode &&
                    isAllowedAssetLocation(it)
            }
        }

        val patchesArray = json.optJSONArray("patches")
        val patches = buildList {
            if (patchesArray != null) {
                for (i in 0 until patchesArray.length()) {
                    val obj = patchesArray.optJSONObject(i) ?: continue
                    val target = obj.optString("target", "universal").trim().lowercase(Locale.ROOT)
                    val targetAsset = when (target) {
                        "arm64" -> arm64 ?: continue
                        "universal" -> universal
                        else -> continue
                    }
                    val fromCode = obj.optInt("fromVersionCode", 0)
                    val fromSha = obj.optString("fromSha256", "").trim()
                    val patchName = obj.optString("patchName", "").trim()
                    val patchUrl = obj.optString("patchUrl", "").trim()
                    val patchSha = obj.optString("patchSha256", "").trim()
                    val patchSize = obj.optLong("patchSize", 0L)
                    if (fromCode <= 0 || fromSha.isEmpty() || patchName.isEmpty() ||
                        patchUrl.isEmpty() || patchSha.isEmpty() || patchSize <= 0L ||
                        patchSize > MAX_PATCH_BYTES
                    ) {
                        continue
                    }
                    val patch = PatchAsset(
                        fromVersionCode = fromCode,
                        fromSha256 = fromSha,
                        target = target,
                        patchName = patchName,
                        patchUrl = patchUrl,
                        patchSha256 = patchSha,
                        patchSize = patchSize,
                        targetAsset = targetAsset
                    )
                    if (isAllowedPatchLocation(patch)) add(patch)
                }
            }
        }
        return UpdatePlan(universal = universal, arm64 = arm64, patches = patches)
    }

    fun selectFullAsset(plan: UpdatePlan, supportedAbis: Array<String>): Asset {
        val prefersArm64 = supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }
        return if (prefersArm64 && plan.arm64 != null) plan.arm64 else plan.universal
    }

    fun selectPatch(
        plan: UpdatePlan,
        installedVersionCode: Int,
        installedApkSha256: String?,
        supportedAbis: Array<String>
    ): PatchAsset? {
        if (installedApkSha256.isNullOrBlank()) return null
        val prefersArm64 = supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }
        val matching = plan.patches.filter { patch ->
            patch.fromVersionCode == installedVersionCode &&
                digestMatches(patch.fromSha256, installedApkSha256)
        }
        if (matching.isEmpty()) return null
        if (prefersArm64) {
            matching.firstOrNull { it.target == "arm64" }?.let { return it }
        }
        return matching.firstOrNull { it.target == "universal" } ?: matching.firstOrNull()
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

    fun isAllowedPatchLocation(patch: PatchAsset?): Boolean {
        if (patch == null) return false
        if (!PATCH_FILE.matcher(patch.patchName).matches()) return false
        val expectedGithub = "${GITHUB_APK_PREFIX}v${patch.targetAsset.versionName}/${patch.patchName}"
        return patch.patchUrl == expectedGithub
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

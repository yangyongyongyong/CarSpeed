package com.thomas.carspeed

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.amap.api.location.AMapLocationClient
import com.amap.api.maps.MapsInitializer
import com.amap.api.navi.AMapNavi
import com.amap.api.services.core.ServiceSettings
import java.security.MessageDigest
import java.util.Locale

enum class MapProviderMode(val id: String, val labelRes: Int) {
    AMAP_FIRST("amap_first", R.string.map_provider_amap_first),
    BAIDU_FIRST("baidu_first", R.string.map_provider_baidu_first),
    AMAP_ONLY("amap_only", R.string.map_provider_amap_only),
    BAIDU_ONLY("baidu_only", R.string.map_provider_baidu_only);

    companion object {
        fun fromId(id: String?): MapProviderMode {
            return entries.firstOrNull { it.id == id } ?: AMAP_FIRST
        }
    }
}

data class MapKeyConfig(
    val providerMode: MapProviderMode = MapProviderMode.AMAP_FIRST,
    val amapApiKey: String = "",
    val amapWebKey: String = "",
    val baiduAk: String = "",
    val baiduSk: String = ""
)

object MapProviderSettings {
    const val PREF_MAP_PROVIDER_MODE = "map_provider_mode"
    const val PREF_AMAP_API_KEY = "amap_android_api_key_override"
    const val PREF_AMAP_WEB_KEY = "amap_web_api_key"
    const val PREF_BAIDU_AK = "baidu_map_ak"
    const val PREF_BAIDU_SK = "baidu_map_sk"

    private const val BUNDLED_AMAP_META = "com.amap.api.v2.apikey"
    private val AMAP_KEY_REGEX = Regex("^[0-9a-fA-F]{32}$")

    fun load(context: Context): MapKeyConfig {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        return MapKeyConfig(
            providerMode = MapProviderMode.fromId(prefs.getString(PREF_MAP_PROVIDER_MODE, null)),
            amapApiKey = prefs.getString(PREF_AMAP_API_KEY, "").orEmpty().trim(),
            amapWebKey = prefs.getString(PREF_AMAP_WEB_KEY, "").orEmpty().trim(),
            baiduAk = prefs.getString(PREF_BAIDU_AK, "").orEmpty().trim(),
            baiduSk = prefs.getString(PREF_BAIDU_SK, "").orEmpty().trim()
        )
    }

    fun save(context: Context, config: MapKeyConfig) {
        context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_MAP_PROVIDER_MODE, config.providerMode.id)
            .putString(PREF_AMAP_API_KEY, config.amapApiKey.trim())
            .putString(PREF_AMAP_WEB_KEY, config.amapWebKey.trim())
            .putString(PREF_BAIDU_AK, config.baiduAk.trim())
            .putString(PREF_BAIDU_SK, config.baiduSk.trim())
            .apply()
        applyAmapKey(context)
    }

    fun isValidAmapKey(key: String): Boolean {
        val trimmed = key.trim()
        return trimmed.isNotEmpty() && AMAP_KEY_REGEX.matches(trimmed)
    }

    fun isValidBaiduKey(ak: String): Boolean {
        val trimmed = ak.trim()
        return trimmed.length in 8..128 && trimmed.none { it.isWhitespace() }
    }

    fun bundledAmapKey(context: Context): String {
        return runCatching {
            @Suppress("DEPRECATION")
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getApplicationInfo(
                    context.packageName,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())
                )
            } else {
                context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            }
            appInfo.metaData?.getString(BUNDLED_AMAP_META)?.trim().orEmpty()
        }.getOrDefault("")
    }

    fun effectiveAmapKey(context: Context): String {
        val custom = load(context).amapApiKey
        if (isValidAmapKey(custom)) return custom
        return bundledAmapKey(context)
    }

    fun hasAnyAmapKey(context: Context): Boolean = isValidAmapKey(effectiveAmapKey(context))

    fun hasBaiduKey(context: Context): Boolean = isValidBaiduKey(load(context).baiduAk)

    /**
     * 运行时注入用户填写的高德 Key。
     * 注意：高德 SDK 调用 setApiKey 后会重置静态隐私合规状态，因此前后都要重新同步 PrivacyConsent。
     */
    fun applyAmapKey(context: Context) {
        val appContext = context.applicationContext
        val custom = load(appContext).amapApiKey
        if (!isValidAmapKey(custom)) return
        PrivacyConsent.applyToSdk(appContext)
        runCatching { MapsInitializer.setApiKey(custom) }
        runCatching { AMapLocationClient.setApiKey(custom) }
        runCatching { ServiceSettings.getInstance().setApiKey(custom) }
        runCatching { AMapNavi.setApiKey(appContext, custom) }
        PrivacyConsent.applyToSdk(appContext)
    }

    fun appSigningSha1(context: Context): String? {
        return runCatching {
            val pm = context.packageManager
            val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                    ?: return@runCatching null
                val cert = info.signingCertificateHistory?.firstOrNull()
                    ?: info.apkContentsSigners?.firstOrNull()
                    ?: return@runCatching null
                cert.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val sig = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                    .signatures?.firstOrNull() ?: return@runCatching null
                sig.toByteArray()
            }
            MessageDigest.getInstance("SHA1")
                .digest(certBytes)
                .joinToString(":") { byte -> String.format(Locale.US, "%02X", byte) }
        }.getOrNull()
    }

    fun copyPackageAndSha1(context: Context): Boolean {
        val sha1 = appSigningSha1(context) ?: return false
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        val text = "包名: ${context.packageName}\nSHA1: $sha1"
        cm.setPrimaryClip(ClipData.newPlainText("carspeed-map-cert", text))
        return true
    }

    fun maskKey(key: String): String {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return "未配置"
        if (trimmed.length <= 8) return "已配置(${trimmed.length}位)"
        return "${trimmed.take(4)}…${trimmed.takeLast(4)}"
    }
}

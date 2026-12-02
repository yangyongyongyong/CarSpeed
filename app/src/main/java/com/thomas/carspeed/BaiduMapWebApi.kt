package com.thomas.carspeed

import com.amap.api.maps.model.LatLng
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

/**
 * 百度地图 Web 服务 REST 接口封装（使用用户自持的 AK / 可选 SK）。
 *
 * 统一请求/返回 GCJ-02 坐标，直接与当前高德底图、收藏点、跳转高德导航和轨迹匹配体系互通。
 * 当服务端点支持 SK 校验时，自动按百度官方 SN 算法追加 `sn` 参数。
 */
internal object BaiduMapWebApi {
    private const val BASE_URL = "https://api.map.baidu.com"
    private const val PATH_SUGGESTION = "/place/v2/suggestion"
    private const val PATH_REVERSE_GEOCODE = "/reverse_geocoding/v3/"
    private const val PATH_DRIVING_V2 = "/direction/v2/driving"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000

    fun computeSn(path: String, params: List<Pair<String, String>>, sk: String): String {
        val query = params.joinToString("&") { (key, value) ->
            "${encodeBaiduQuery(key)}=${encodeBaiduQuery(value)}"
        }
        val raw = encodeBaiduQuery("$path?$query$sk")
        val md5 = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return md5.joinToString("") { byte -> String.format(Locale.US, "%02x", byte) }
    }

    fun buildSignedUrl(
        path: String,
        params: List<Pair<String, String>>,
        ak: String,
        sk: String = ""
    ): String {
        val withAk = params + ("ak" to ak.trim())
        val finalParams = if (sk.isNotBlank()) {
            withAk + ("sn" to computeSn(path, withAk, sk.trim()))
        } else {
            withAk
        }
        val query = finalParams.joinToString("&") { (key, value) ->
            "${encodeUrlParam(key)}=${encodeUrlParam(value)}"
        }
        return "$BASE_URL$path?$query"
    }

    data class SuggestResponse(
        val tips: List<PlaceTip>,
        val errorMessage: String? = null
    )

    fun suggest(
        keyword: String,
        ak: String,
        sk: String = "",
        biasLatitude: Double? = null,
        biasLongitude: Double? = null
    ): List<PlaceTip> {
        return suggestWithStatus(keyword, ak, sk, biasLatitude, biasLongitude).tips
    }

    fun suggestWithStatus(
        keyword: String,
        ak: String,
        sk: String = "",
        biasLatitude: Double? = null,
        biasLongitude: Double? = null
    ): SuggestResponse {
        val trimmedKey = ak.trim()
        val trimmedQuery = keyword.trim()
        if (trimmedKey.isEmpty() || trimmedQuery.isEmpty()) return SuggestResponse(emptyList())
        val params = mutableListOf(
            "query" to trimmedQuery,
            "region" to "全国",
            "city_limit" to "false",
            "ret_coordtype" to "gcj02ll",
            "output" to "json"
        )
        if (biasLatitude != null && biasLongitude != null &&
            biasLatitude.isFinite() && biasLongitude.isFinite()
        ) {
            params += "location" to String.format(Locale.US, "%.6f,%.6f", biasLatitude, biasLongitude)
            params += "coord_type" to "2"
        }
        val url = buildSignedUrl(
            path = PATH_SUGGESTION,
            params = params,
            ak = trimmedKey,
            sk = sk
        )
        val body = httpGet(url) ?: return SuggestResponse(emptyList(), "百度搜索请求失败，请检查网络")
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return SuggestResponse(emptyList(), "百度返回数据异常")
        val status = json.optInt("status", -1)
        if (status != 0) {
            val msg = json.optString("message", "").trim()
            return SuggestResponse(
                emptyList(),
                "百度搜索错误($status)${if (msg.isNotEmpty()) "：$msg" else ""}"
            )
        }
        return SuggestResponse(parseSuggestionsJson(body), null)
    }

    fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        ak: String,
        sk: String = "",
        coordType: String = "gcj02ll"
    ): PlaceSuggest.Place? {
        val trimmedKey = ak.trim()
        if (trimmedKey.isEmpty() || !latitude.isFinite() || !longitude.isFinite()) return null
        val coord = String.format(Locale.US, "%.6f,%.6f", latitude, longitude)
        val url = buildSignedUrl(
            path = PATH_REVERSE_GEOCODE,
            params = listOf(
                "location" to coord,
                "coordtype" to coordType,
                "ret_coordtype" to "gcj02ll",
                "extensions_poi" to "1",
                "output" to "json"
            ),
            ak = trimmedKey,
            sk = sk
        )
        val body = httpGet(url) ?: return null
        return parseReverseGeocodeJson(body)
    }

    fun calculateDrivingRoutes(
        start: PlaceTip,
        end: PlaceTip,
        ak: String,
        sk: String = ""
    ): List<PlannedRoute> {
        val trimmedKey = ak.trim()
        if (trimmedKey.isEmpty()) return emptyList()
        val origin = String.format(Locale.US, "%.6f,%.6f", start.latitude, start.longitude)
        val destination = String.format(Locale.US, "%.6f,%.6f", end.latitude, end.longitude)
        val url = buildSignedUrl(
            path = PATH_DRIVING_V2,
            params = listOf(
                "origin" to origin,
                "destination" to destination,
                "coord_type" to "gcj02",
                "ret_coordtype" to "gcj02",
                "alternatives" to "1",
                "output" to "json"
            ),
            ak = trimmedKey,
            sk = sk
        )
        val body = httpGet(url) ?: return emptyList()
        return parseDrivingRoutesJson(body)
    }

    internal fun parseSuggestionsJson(raw: String): List<PlaceTip> {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (json.optInt("status", -1) != 0) return emptyList()
        val array = json.optJSONArray("result") ?: return emptyList()
        val tips = mutableListOf<PlaceTip>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val name = item.optString("name", "").trim()
            if (name.isEmpty()) continue
            val location = item.optJSONObject("location") ?: continue
            val lat = location.optDouble("lat", Double.NaN)
            val lon = location.optDouble("lng", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) continue
            val detail = listOf(
                item.optString("province", ""),
                item.optString("city", ""),
                item.optString("district", ""),
                item.optString("address", "")
            )
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != name }
                .distinct()
                .joinToString(" ")
            tips += PlaceTip(
                name = name,
                detail = detail,
                latitude = lat,
                longitude = lon,
                poiId = item.optString("uid", "")
            )
        }
        return tips
    }

    internal fun parseReverseGeocodeJson(raw: String): PlaceSuggest.Place? {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (json.optInt("status", -1) != 0) return null
        val result = json.optJSONObject("result") ?: return null
        val formatted = result.optString("formatted_address", "").trim()
        val pois = result.optJSONArray("pois")
        val firstPoiName = pois?.optJSONObject(0)?.optString("name", "")?.trim().orEmpty()
        val addressComponent = result.optJSONObject("addressComponent")
        val fallbackRoad = listOf(
            addressComponent?.optString("city", "").orEmpty(),
            addressComponent?.optString("district", "").orEmpty(),
            addressComponent?.optString("street", "").orEmpty(),
            addressComponent?.optString("street_number", "").orEmpty()
        )
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("")
        val streetAddress = formatted.ifBlank { fallbackRoad }
        return when {
            firstPoiName.isBlank() && streetAddress.isBlank() -> null
            firstPoiName.isBlank() -> PlaceSuggest.Place(name = streetAddress, detail = "")
            else -> PlaceSuggest.Place(name = firstPoiName, detail = streetAddress)
        }
    }

    internal fun parseDrivingRoutesJson(raw: String): List<PlannedRoute> {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (json.optInt("status", -1) != 0) return emptyList()
        val result = json.optJSONObject("result") ?: return emptyList()
        val routesArray = result.optJSONArray("routes") ?: return emptyList()
        val routes = mutableListOf<PlannedRoute>()
        for (index in 0 until routesArray.length()) {
            val routeObj = routesArray.optJSONObject(index) ?: continue
            val points = parseRoutePoints(routeObj.optJSONArray("steps"))
            if (points.size < 2) continue
            val tag = routeObj.optString("tag", "").trim()
            val label = if (tag.isNotEmpty()) "百度·$tag" else "百度路线 ${index + 1}"
            routes += PlannedRoute(
                id = index,
                label = label,
                durationSeconds = routeObj.optInt("duration", 0).coerceAtLeast(0),
                distanceMeters = routeObj.optInt("distance", 0).coerceAtLeast(0),
                tollYuan = routeObj.optInt("toll", 0).coerceAtLeast(0),
                points = points,
                radars = emptyList()
            )
        }
        return routes
    }

    private fun parseRoutePoints(steps: JSONArray?): List<LatLng> {
        if (steps == null) return emptyList()
        val points = ArrayList<LatLng>()
        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i) ?: continue
            val path = step.optString("path", "").trim()
            if (path.isEmpty()) continue
            path.split(';').forEach { pair ->
                val parts = pair.split(',')
                if (parts.size != 2) return@forEach
                val lon = parts[0].trim().toDoubleOrNull() ?: return@forEach
                val lat = parts[1].trim().toDoubleOrNull() ?: return@forEach
                if (!lat.isFinite() || !lon.isFinite()) return@forEach
                val next = LatLng(lat, lon)
                val last = points.lastOrNull()
                if (last == null || last.latitude != next.latitude || last.longitude != next.longitude) {
                    points += next
                }
            }
        }
        return points
    }

    private fun httpGet(urlString: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                reader.readText()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** 百度 SN 规则使用 Java URLEncoder.encode（UTF-8），并对空格转 `%20` 兼容路径拼接。 */
    private fun encodeBaiduQuery(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun encodeUrlParam(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
    }
}

package com.thomas.carspeed

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.amap.api.services.core.AMapException
import com.amap.api.services.core.LatLonPoint
import com.amap.api.services.help.Inputtips
import com.amap.api.services.help.InputtipsQuery
import com.amap.api.services.core.PoiItemV2
import com.amap.api.services.poisearch.PoiResultV2
import com.amap.api.services.poisearch.PoiSearchV2
import java.util.concurrent.Executors

internal data class PlaceTip(
    val name: String,
    val detail: String,
    val latitude: Double,
    val longitude: Double,
    val poiId: String
)

/** 起点终点的输入提示。坐标统一保持 GCJ-02 地图坐标，支持高德 Inputtips/PoiSearch 与百度 Web API 切换/兜底。 */
internal class PlaceSuggest(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private var requestId = 0
    private var geocodeId = 0

    fun describe(
        latitude: Double,
        longitude: Double,
        onResult: (String) -> Unit
    ) {
        describePlace(latitude, longitude) { place ->
            onResult(place?.label().orEmpty())
        }
    }

    data class Place(val name: String, val detail: String) {
        fun label(): String = when {
            name.isBlank() -> detail
            detail.isBlank() || detail == name -> name
            else -> "$name $detail"
        }
    }

    fun describePlace(
        latitude: Double,
        longitude: Double,
        onResult: (Place?) -> Unit
    ) {
        val id = ++geocodeId
        val config = MapProviderSettings.load(appContext)
        val hasBaidu = MapProviderSettings.isValidBaiduKey(config.baiduAk)
        val hasAmap = MapProviderSettings.hasAnyAmapKey(appContext)
        when (config.providerMode) {
            MapProviderMode.BAIDU_ONLY -> {
                if (hasBaidu) {
                    describePlaceBaidu(id, latitude, longitude, config, fallbackAmap = false, onResult)
                } else {
                    mainHandler.post { if (id == geocodeId) onResult(null) }
                }
            }
            MapProviderMode.BAIDU_FIRST -> {
                if (hasBaidu) {
                    describePlaceBaidu(id, latitude, longitude, config, fallbackAmap = hasAmap, onResult)
                } else {
                    describePlaceAmap(id, latitude, longitude, config, fallbackBaidu = false, onResult)
                }
            }
            MapProviderMode.AMAP_ONLY -> {
                describePlaceAmap(id, latitude, longitude, config, fallbackBaidu = false, onResult)
            }
            MapProviderMode.AMAP_FIRST -> {
                if (hasAmap || !hasBaidu) {
                    describePlaceAmap(id, latitude, longitude, config, fallbackBaidu = hasBaidu, onResult)
                } else {
                    describePlaceBaidu(id, latitude, longitude, config, fallbackAmap = false, onResult)
                }
            }
        }
    }

    private fun describePlaceBaidu(
        id: Int,
        latitude: Double,
        longitude: Double,
        config: MapKeyConfig,
        fallbackAmap: Boolean,
        onResult: (Place?) -> Unit
    ) {
        runCatching {
            networkExecutor.execute {
                val place = BaiduMapWebApi.reverseGeocode(
                    latitude = latitude,
                    longitude = longitude,
                    ak = config.baiduAk,
                    sk = config.baiduSk,
                    coordType = "gcj02ll"
                )
                mainHandler.post {
                    if (id != geocodeId) return@post
                    if (place != null || !fallbackAmap) {
                        onResult(place)
                    } else {
                        describePlaceAmap(id, latitude, longitude, config, fallbackBaidu = false, onResult)
                    }
                }
            }
        }.onFailure {
            if (fallbackAmap) {
                describePlaceAmap(id, latitude, longitude, config, fallbackBaidu = false, onResult)
            } else {
                mainHandler.post { if (id == geocodeId) onResult(null) }
            }
        }
    }

    private fun describePlaceAmap(
        id: Int,
        latitude: Double,
        longitude: Double,
        config: MapKeyConfig,
        fallbackBaidu: Boolean,
        onResult: (Place?) -> Unit
    ) {
        MapProviderSettings.applyAmapKey(appContext)
        val query = com.amap.api.services.geocoder.RegeocodeQuery(
            LatLonPoint(latitude, longitude),
            200f,
            LAT_LON_TYPE_AUTONAVI
        )
        val search = runCatching { com.amap.api.services.geocoder.GeocodeSearch(appContext) }
            .onFailure {
                AppDiagnosticLog.log(appContext, "PlaceSuggest", "GeocodeSearch init failed", it)
                if (fallbackBaidu) {
                    describePlaceBaidu(id, latitude, longitude, config, fallbackAmap = false, onResult)
                } else {
                    mainHandler.post { if (id == geocodeId) onResult(null) }
                }
            }
            .getOrNull() ?: return
        search.setOnGeocodeSearchListener(
            object : com.amap.api.services.geocoder.GeocodeSearch.OnGeocodeSearchListener {
                override fun onRegeocodeSearched(result: com.amap.api.services.geocoder.RegeocodeResult?, code: Int) {
                    if (id != geocodeId) return
                    val address = result?.regeocodeAddress
                    val poiName = address?.pois?.firstOrNull()?.title.orEmpty().clean()
                    val streetAddress = address?.formatAddress.orEmpty().clean()
                    val place = when {
                        poiName.isBlank() && streetAddress.isBlank() -> null
                        poiName.isBlank() -> Place(name = streetAddress, detail = "")
                        else -> Place(name = poiName, detail = streetAddress)
                    }
                    if (place != null || !fallbackBaidu) {
                        mainHandler.post { if (id == geocodeId) onResult(place) }
                    } else {
                        describePlaceBaidu(id, latitude, longitude, config, fallbackAmap = false, onResult)
                    }
                }

                override fun onGeocodeSearched(
                    result: com.amap.api.services.geocoder.GeocodeResult?,
                    code: Int
                ) = Unit
            }
        )
        runCatching { search.getFromLocationAsyn(query) }.onFailure {
            if (fallbackBaidu) {
                describePlaceBaidu(id, latitude, longitude, config, fallbackAmap = false, onResult)
            } else {
                mainHandler.post { if (id == geocodeId) onResult(null) }
            }
        }
    }

    fun suggest(
        keyword: String,
        biasLatitude: Double? = null,
        biasLongitude: Double? = null,
        onError: ((String) -> Unit)? = null,
        onResult: (List<PlaceTip>) -> Unit
    ) {
        val id = ++requestId
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) {
            deliver(id, emptyList(), onResult)
            return
        }
        val config = MapProviderSettings.load(appContext)
        val hasBaidu = MapProviderSettings.isValidBaiduKey(config.baiduAk)
        val hasAmap = MapProviderSettings.hasAnyAmapKey(appContext)
        if (!hasAmap && !hasBaidu) {
            deliverError(id, "尚未配置高德 Key 或百度 AK，点此前往设置", onError)
            return
        }
        when (config.providerMode) {
            MapProviderMode.BAIDU_ONLY -> {
                if (hasBaidu) {
                    suggestBaidu(id, trimmed, config, biasLatitude, biasLongitude, fallbackAmap = false, onError, onResult)
                } else {
                    deliverError(id, "尚未配置百度地图 AK，点此前往设置", onError)
                }
            }
            MapProviderMode.BAIDU_FIRST -> {
                if (hasBaidu) {
                    suggestBaidu(id, trimmed, config, biasLatitude, biasLongitude, fallbackAmap = hasAmap, onError, onResult)
                } else {
                    suggestAmap(id, trimmed, config, biasLatitude, biasLongitude, fallbackBaidu = false, onError, onResult)
                }
            }
            MapProviderMode.AMAP_ONLY -> {
                if (hasAmap) {
                    suggestAmap(id, trimmed, config, biasLatitude, biasLongitude, fallbackBaidu = false, onError, onResult)
                } else {
                    deliverError(id, "尚未配置高德 Key，点此前往设置", onError)
                }
            }
            MapProviderMode.AMAP_FIRST -> {
                if (hasAmap) {
                    suggestAmap(id, trimmed, config, biasLatitude, biasLongitude, fallbackBaidu = hasBaidu, onError, onResult)
                } else {
                    suggestBaidu(id, trimmed, config, biasLatitude, biasLongitude, fallbackAmap = false, onError, onResult)
                }
            }
        }
    }

    private fun suggestBaidu(
        id: Int,
        keyword: String,
        config: MapKeyConfig,
        biasLatitude: Double?,
        biasLongitude: Double?,
        fallbackAmap: Boolean,
        onError: ((String) -> Unit)?,
        onResult: (List<PlaceTip>) -> Unit
    ) {
        runCatching {
            networkExecutor.execute {
                val res = BaiduMapWebApi.suggestWithStatus(
                    keyword = keyword,
                    ak = config.baiduAk,
                    sk = config.baiduSk,
                    biasLatitude = biasLatitude,
                    biasLongitude = biasLongitude
                )
                if (id != requestId) return@execute
                if (res.tips.isNotEmpty()) {
                    deliver(id, res.tips, onResult)
                } else if (fallbackAmap) {
                    mainHandler.post {
                        if (id == requestId) {
                            suggestAmap(id, keyword, config, biasLatitude, biasLongitude, fallbackBaidu = false, onError, onResult)
                        }
                    }
                } else if (!res.errorMessage.isNullOrBlank()) {
                    deliverError(id, res.errorMessage, onError)
                } else {
                    deliver(id, emptyList(), onResult)
                }
            }
        }.onFailure {
            if (fallbackAmap) {
                suggestAmap(id, keyword, config, biasLatitude, biasLongitude, fallbackBaidu = false, onError, onResult)
            } else {
                deliverError(id, "百度地址搜索异常", onError)
            }
        }
    }

    private fun suggestAmap(
        id: Int,
        keyword: String,
        config: MapKeyConfig,
        biasLatitude: Double?,
        biasLongitude: Double?,
        fallbackBaidu: Boolean,
        onError: ((String) -> Unit)?,
        onResult: (List<PlaceTip>) -> Unit
    ) {
        MapProviderSettings.applyAmapKey(appContext)
        val query = InputtipsQuery(keyword, "").apply {
            cityLimit = false
            if (biasLatitude != null && biasLongitude != null &&
                biasLatitude.isFinite() && biasLongitude.isFinite()
            ) {
                location = LatLonPoint(biasLatitude, biasLongitude)
            }
        }
        val search = runCatching { Inputtips(appContext, query) }
            .onFailure {
                AppDiagnosticLog.log(appContext, "PlaceSuggest", "Inputtips construct exception", it)
                if (fallbackBaidu) {
                    suggestBaidu(id, keyword, config, biasLatitude, biasLongitude, fallbackAmap = false, onError, onResult)
                } else {
                    deliverError(id, "高德输入提示初始化失败，请检查隐私协议与 Key", onError)
                }
            }
            .getOrNull() ?: return
        search.setInputtipsListener { tips, code ->
            if (id != requestId) return@setInputtipsListener
            if (code == AMapException.CODE_AMAP_SUCCESS) {
                val places = tips.orEmpty().mapNotNull { tip ->
                    val point = tip.point ?: return@mapNotNull null
                    val name = tip.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    PlaceTip(
                        name = name,
                        detail = listOfNotNull(tip.district, tip.address)
                            .filter { it.isNotBlank() && it != name }
                            .distinct()
                            .joinToString(" "),
                        latitude = point.latitude,
                        longitude = point.longitude,
                        poiId = tip.poiID.orEmpty()
                    )
                }
                if (places.isNotEmpty()) {
                    deliver(id, places, onResult)
                    return@setInputtipsListener
                }
                // 部分关键词（如公司简称/品牌词）Inputtips 仅返回无坐标提示词，改走 PoiSearch 补足真实候选地点。
                searchAmapPoiFallback(id, keyword, config, fallbackBaidu, onError, onResult)
            } else if (fallbackBaidu) {
                suggestBaidu(id, keyword, config, biasLatitude, biasLongitude, fallbackAmap = false, onError, onResult)
            } else {
                AppDiagnosticLog.log(appContext, "PlaceSuggest", "AMap Inputtips code=$code keyword=$keyword")
                deliverError(id, formatAmapError(code), onError)
            }
        }
        runCatching { search.requestInputtipsAsyn() }.onFailure {
            if (fallbackBaidu) {
                suggestBaidu(id, keyword, config, biasLatitude, biasLongitude, fallbackAmap = false, onError, onResult)
            } else {
                AppDiagnosticLog.log(appContext, "PlaceSuggest", "Inputtips init exception", it)
                deliverError(id, "高德输入提示初始化失败，请检查隐私协议与 Key", onError)
            }
        }
    }

    private fun searchAmapPoiFallback(
        id: Int,
        keyword: String,
        config: MapKeyConfig,
        fallbackBaidu: Boolean,
        onError: ((String) -> Unit)?,
        onResult: (List<PlaceTip>) -> Unit
    ) {
        runCatching {
            val poiQuery = PoiSearchV2.Query(keyword, "", "").apply {
                pageSize = 6
                pageNum = 0
                cityLimit = false
            }
            val poiSearch = PoiSearchV2(appContext, poiQuery)
            poiSearch.setOnPoiSearchListener(object : PoiSearchV2.OnPoiSearchListener {
                override fun onPoiSearched(result: PoiResultV2?, code: Int) {
                    if (id != requestId) return
                    val items = if (code == AMapException.CODE_AMAP_SUCCESS) {
                        result?.pois.orEmpty().mapNotNull { item ->
                            val point = item.latLonPoint ?: return@mapNotNull null
                            val name = item.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                            PlaceTip(
                                name = name,
                                detail = listOfNotNull(item.cityName, item.adName, item.snippet)
                                    .filter { it.isNotBlank() && it != name }
                                    .distinct()
                                    .joinToString(" "),
                                latitude = point.latitude,
                                longitude = point.longitude,
                                poiId = item.poiId.orEmpty()
                            )
                        }
                    } else {
                        emptyList()
                    }
                    if (items.isNotEmpty() || !fallbackBaidu) {
                        deliver(id, items, onResult)
                    } else {
                        suggestBaidu(id, keyword, config, null, null, fallbackAmap = false, onError, onResult)
                    }
                }

                override fun onPoiItemSearched(item: PoiItemV2?, code: Int) = Unit
            })
            poiSearch.searchPOIAsyn()
        }.onFailure {
            if (fallbackBaidu) {
                suggestBaidu(id, keyword, config, null, null, fallbackAmap = false, onError, onResult)
            } else {
                deliver(id, emptyList(), onResult)
            }
        }
    }

    fun cancel() {
        requestId++
        geocodeId++
    }

    private fun deliver(id: Int, places: List<PlaceTip>, onResult: (List<PlaceTip>) -> Unit) {
        if (id != requestId) return
        if (Looper.myLooper() == Looper.getMainLooper()) onResult(places)
        else mainHandler.post { if (id == requestId) onResult(places) }
    }

    private fun deliverError(id: Int, message: String, onError: ((String) -> Unit)?) {
        if (id != requestId || onError == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) onError(message)
        else mainHandler.post { if (id == requestId) onError(message) }
    }

    private fun formatAmapError(code: Int): String = when (code) {
        1001, 1002 -> "高德 Key 无效($code)，点此前往配置"
        1008 -> "高德 Key 签名 SHA1/包名不匹配(1008)，点此核对 SHA1"
        1003, 1004 -> "高德 Key 配额已超限($code)"
        1804, 1806 -> "网络连接失败($code)，请检查网络"
        else -> "高德搜索失败(错误码 $code)"
    }

    private companion object {
        const val LAT_LON_TYPE_AUTONAVI = "autonavi"
    }

    private fun String.clean(): String = trim().trimStart('#').trim()
}

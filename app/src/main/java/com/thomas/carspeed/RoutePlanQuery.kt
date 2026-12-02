package com.thomas.carspeed

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.amap.api.maps.model.LatLng
import com.amap.api.navi.AMapNavi
import com.amap.api.navi.AMapNaviIndependentRouteListener
import com.amap.api.navi.SimpleNaviListener
import com.amap.api.navi.enums.AimLessMode
import com.amap.api.navi.enums.PathPlanningStrategy
import com.amap.api.navi.model.AMapCalcRouteResult
import com.amap.api.navi.model.AMapNaviPath
import com.amap.api.navi.model.AMapNaviPathGroup
import com.amap.api.navi.model.NaviPath
import com.amap.api.navi.model.NaviPoi
import java.util.concurrent.Executors

internal enum class RoutePlanError {
    NO_ROUTE,
    FAILED
}

internal data class PlannedRoute(
    val id: Int,
    val label: String,
    val durationSeconds: Int,
    val distanceMeters: Int,
    val tollYuan: Int,
    val points: List<LatLng>,
    val radars: List<VideoTrackRadar>
)

/**
 * 按起点终点算出多条驾车路线，并带上每条路上的测速雷达（高德 SDK）或作为百度路线规划兜底/首选。
 * 测速雷达正在巡航时先把巡航让开，算完立刻把巡航开回去，不用用户先去关掉。
 */
internal class RoutePlanQuery(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private var requestId = 0
    private var navi: AMapNavi? = null
    private var listener: SimpleNaviListener? = null
    private var onSuccess: ((List<PlannedRoute>) -> Unit)? = null
    private var onError: ((RoutePlanError) -> Unit)? = null
    private var cruisePaused = false

    fun calculate(
        start: PlaceTip,
        end: PlaceTip,
        onSuccess: (List<PlannedRoute>) -> Unit,
        onError: (RoutePlanError) -> Unit
    ) {
        cancel()
        val id = ++requestId
        this.onSuccess = onSuccess
        this.onError = onError
        val config = MapProviderSettings.load(appContext)
        val hasBaidu = MapProviderSettings.isValidBaiduKey(config.baiduAk)
        val hasAmap = MapProviderSettings.hasAnyAmapKey(appContext) && PrivacyConsent.isAgreed(appContext)
        when (config.providerMode) {
            MapProviderMode.BAIDU_ONLY -> {
                if (hasBaidu) {
                    calculateBaidu(id, start, end, config, fallbackAmap = false)
                } else {
                    deliverError(id, RoutePlanError.FAILED)
                }
            }
            MapProviderMode.BAIDU_FIRST -> {
                if (hasBaidu) {
                    calculateBaidu(id, start, end, config, fallbackAmap = hasAmap)
                } else {
                    calculateAmap(id, start, end, config, fallbackBaidu = false)
                }
            }
            MapProviderMode.AMAP_ONLY -> {
                calculateAmap(id, start, end, config, fallbackBaidu = false)
            }
            MapProviderMode.AMAP_FIRST -> {
                if (hasAmap || !hasBaidu) {
                    calculateAmap(id, start, end, config, fallbackBaidu = hasBaidu)
                } else {
                    calculateBaidu(id, start, end, config, fallbackAmap = false)
                }
            }
        }
    }

    private fun calculateBaidu(
        id: Int,
        start: PlaceTip,
        end: PlaceTip,
        config: MapKeyConfig,
        fallbackAmap: Boolean
    ) {
        runCatching {
            networkExecutor.execute {
                val routes = BaiduMapWebApi.calculateDrivingRoutes(start, end, config.baiduAk, config.baiduSk)
                mainHandler.post {
                    if (id != requestId) return@post
                    if (routes.isNotEmpty()) {
                        deliverSuccess(id, routes)
                    } else if (fallbackAmap) {
                        calculateAmap(id, start, end, config, fallbackBaidu = false)
                    } else {
                        deliverError(id, RoutePlanError.NO_ROUTE)
                    }
                }
            }
        }.onFailure {
            if (fallbackAmap) {
                calculateAmap(id, start, end, config, fallbackBaidu = false)
            } else {
                deliverError(id, RoutePlanError.FAILED)
            }
        }
    }

    private fun calculateAmap(
        id: Int,
        start: PlaceTip,
        end: PlaceTip,
        config: MapKeyConfig,
        fallbackBaidu: Boolean
    ) {
        val navi = if (PrivacyConsent.isAgreed(appContext)) {
            runCatching { AMapNavi.getInstance(appContext) }.getOrNull()
        } else {
            null
        }
        if (navi == null) {
            if (fallbackBaidu) calculateBaidu(id, start, end, config, fallbackAmap = false)
            else deliverError(id, RoutePlanError.FAILED)
            return
        }
        this.navi = navi
        pauseCruiseIfNeeded(navi)
        val listener = object : SimpleNaviListener() {
            override fun onCalculateRouteSuccess(result: AMapCalcRouteResult?) {
                finishIfReady(id)
            }

            override fun onCalculateRouteSuccess(routeIds: IntArray?) {
                finishIfReady(id)
            }

            override fun onCalculateRouteFailure(errorInfo: Int) {
                onAmapFailure(id, start, end, config, fallbackBaidu)
            }

            override fun onCalculateRouteFailure(result: AMapCalcRouteResult?) {
                onAmapFailure(id, start, end, config, fallbackBaidu)
            }
        }
        this.listener = listener
        navi.addAMapNaviListener(listener)
        val started = runCatching {
            navi.calculateDriveRoute(
                NaviPoi(start.name, LatLng(start.latitude, start.longitude), start.poiId),
                NaviPoi(end.name, LatLng(end.latitude, end.longitude), end.poiId),
                null,
                PathPlanningStrategy.DRIVING_MULTIPLE_ROUTES_DEFAULT
            )
        }.getOrDefault(false)
        if (!started) {
            onAmapFailure(id, start, end, config, fallbackBaidu)
            return
        }
        mainHandler.postDelayed({
            if (id != requestId) return@postDelayed
            val routes = runCatching { readRoutes() }.getOrDefault(emptyList())
            if (routes.isNotEmpty()) {
                detach()
                deliverSuccess(id, routes)
            } else if (fallbackBaidu) {
                detach()
                calculateBaidu(id, start, end, config, fallbackAmap = false)
            } else {
                deliverError(id, RoutePlanError.NO_ROUTE)
            }
        }, TIMEOUT_MS)
    }

    private fun onAmapFailure(
        id: Int,
        start: PlaceTip,
        end: PlaceTip,
        config: MapKeyConfig,
        fallbackBaidu: Boolean
    ) {
        if (id != requestId) return
        if (fallbackBaidu) {
            detach()
            calculateBaidu(id, start, end, config, fallbackAmap = false)
        } else {
            deliverError(id, RoutePlanError.FAILED)
        }
    }


    /**
     * 在不打断主动巡航监听的情况下后台动态重算路线（用于偏离规划路线后的自动重规划）。
     */
    fun calculateIndependent(
        start: PlaceTip,
        end: PlaceTip,
        onSuccess: (List<PlannedRoute>) -> Unit,
        onError: (RoutePlanError) -> Unit
    ) {
        cancel()
        val id = ++requestId
        this.onSuccess = onSuccess
        this.onError = onError
        val config = MapProviderSettings.load(appContext)
        val hasBaidu = MapProviderSettings.isValidBaiduKey(config.baiduAk)
        val hasAmap = MapProviderSettings.hasAnyAmapKey(appContext) && PrivacyConsent.isAgreed(appContext)
        when (config.providerMode) {
            MapProviderMode.BAIDU_ONLY -> {
                if (hasBaidu) calculateBaidu(id, start, end, config, fallbackAmap = false)
                else deliverError(id, RoutePlanError.FAILED)
            }
            MapProviderMode.BAIDU_FIRST -> {
                if (hasBaidu) calculateBaidu(id, start, end, config, fallbackAmap = hasAmap)
                else calculateAmapIndependent(id, start, end, config, fallbackBaidu = false)
            }
            MapProviderMode.AMAP_ONLY -> {
                calculateAmapIndependent(id, start, end, config, fallbackBaidu = false)
            }
            MapProviderMode.AMAP_FIRST -> {
                if (hasAmap || !hasBaidu) {
                    calculateAmapIndependent(id, start, end, config, fallbackBaidu = hasBaidu)
                } else {
                    calculateBaidu(id, start, end, config, fallbackAmap = false)
                }
            }
        }
    }

    private fun calculateAmapIndependent(
        id: Int,
        start: PlaceTip,
        end: PlaceTip,
        config: MapKeyConfig,
        fallbackBaidu: Boolean
    ) {
        val navi = if (PrivacyConsent.isAgreed(appContext)) {
            runCatching { AMapNavi.getInstance(appContext) }.getOrNull()
        } else {
            null
        }
        if (navi == null) {
            if (fallbackBaidu) calculateBaidu(id, start, end, config, fallbackAmap = false)
            else deliverError(id, RoutePlanError.FAILED)
            return
        }
        this.navi = navi
        val started = runCatching {
            navi.independentCalculateRoute(
                NaviPoi(start.name, LatLng(start.latitude, start.longitude), start.poiId),
                NaviPoi(end.name, LatLng(end.latitude, end.longitude), end.poiId),
                null,
                PathPlanningStrategy.DRIVING_MULTIPLE_ROUTES_DEFAULT,
                0,
                object : AMapNaviIndependentRouteListener {
                    override fun onIndependentCalculateSuccess(group: AMapNaviPathGroup?) {
                        if (id != requestId) return
                        val routes = runCatching { readIndependentRoutes(group) }.getOrDefault(emptyList())
                        runCatching { group?.destroy() }
                        if (routes.isNotEmpty()) {
                            mainHandler.removeCallbacksAndMessages(null)
                            deliverSuccess(id, routes)
                        } else if (fallbackBaidu) {
                            mainHandler.removeCallbacksAndMessages(null)
                            calculateBaidu(id, start, end, config, fallbackAmap = false)
                        } else {
                            deliverError(id, RoutePlanError.NO_ROUTE)
                        }
                    }

                    override fun onIndependentCalculateFail(result: AMapCalcRouteResult?) {
                        if (id != requestId) return
                        mainHandler.removeCallbacksAndMessages(null)
                        if (fallbackBaidu) {
                            calculateBaidu(id, start, end, config, fallbackAmap = false)
                        } else {
                            deliverError(id, RoutePlanError.FAILED)
                        }
                    }
                }
            )
        }.getOrDefault(false)
        if (!started) {
            if (fallbackBaidu) calculateBaidu(id, start, end, config, fallbackAmap = false)
            else deliverError(id, RoutePlanError.FAILED)
            return
        }
        mainHandler.postDelayed({
            if (id != requestId) return@postDelayed
            if (fallbackBaidu) calculateBaidu(id, start, end, config, fallbackAmap = false)
            else deliverError(id, RoutePlanError.NO_ROUTE)
        }, TIMEOUT_MS)
    }

    private fun readIndependentRoutes(group: AMapNaviPathGroup?): List<PlannedRoute> {
        val paths = group?.naviPaths ?: return emptyList()
        return paths.mapIndexedNotNull { idx, path ->
            readNaviPath(idx, path)
        }
    }

    private fun readNaviPath(id: Int, path: NaviPath?): PlannedRoute? {
        if (path == null) return null
        val inner = path.amapNaviPath
        if (inner != null) {
            val points = coordinates(inner)
            if (points.size >= 2) {
                return PlannedRoute(
                    id = id,
                    label = inner.labels.orEmpty(),
                    durationSeconds = inner.allTime,
                    distanceMeters = inner.allLength,
                    tollYuan = inner.tollCost,
                    points = points,
                    radars = RoutePlanFormat.radars(cameras(inner))
                )
            }
        }
        val direct = path.coordList.orEmpty().map { LatLng(it.latitude, it.longitude) }
        val points = if (direct.size >= 2) {
            direct
        } else {
            path.steps.orEmpty().flatMap { step ->
                step.coords.orEmpty().map { LatLng(it.latitude, it.longitude) }
            }
        }
        if (points.size < 2) return null
        val cams = path.cameras.orEmpty().map { camera ->
            val speed = camera.cameraSpeed.takeIf { it > 0 }
                ?: camera.speed?.firstOrNull { it > 0 }
                ?: 0
            RouteCameraSnapshot(
                type = camera.cameraType,
                speedKmh = speed,
                latitude = camera.y,
                longitude = camera.x
            )
        }
        return PlannedRoute(
            id = id,
            label = "",
            durationSeconds = path.allTime,
            distanceMeters = path.allLength,
            tollYuan = path.tollCost,
            points = points,
            radars = RoutePlanFormat.radars(cams)
        )
    }

    fun cancel() {
        requestId++
        onSuccess = null
        onError = null
        detach()
    }

    private fun finishIfReady(id: Int) {
        if (id != requestId) return
        val routes = runCatching { readRoutes() }.getOrDefault(emptyList())
        if (routes.isEmpty()) return
        detach()
        deliverSuccess(id, routes)
    }

    private fun readRoutes(): List<PlannedRoute> {
        val paths = navi?.naviPaths?.takeIf { it.isNotEmpty() }
            ?: navi?.naviPath?.let { mapOf(0 to it) }
            ?: return emptyList()
        return paths.entries.sortedBy { it.key }.mapNotNull { (id, path) ->
            val points = coordinates(path)
            if (points.size < 2) null else PlannedRoute(
                id = id,
                label = path.labels.orEmpty(),
                durationSeconds = path.allTime,
                distanceMeters = path.allLength,
                tollYuan = path.tollCost,
                points = points,
                radars = RoutePlanFormat.radars(cameras(path))
            )
        }
    }

    private fun cameras(path: AMapNaviPath): List<RouteCameraSnapshot> {
        return path.allCameras.orEmpty().map { camera ->
            val speed = camera.cameraSpeed.takeIf { it > 0 }
                ?: camera.speed?.firstOrNull { it > 0 }
                ?: 0
            RouteCameraSnapshot(
                type = camera.cameraType,
                speedKmh = speed,
                latitude = camera.y,
                longitude = camera.x
            )
        }
    }

    private fun coordinates(path: AMapNaviPath): List<LatLng> {
        val direct = path.coordList.orEmpty().map { LatLng(it.latitude, it.longitude) }
        if (direct.size >= 2) return direct
        return path.steps.orEmpty().flatMap { step ->
            step.coords.orEmpty().map { LatLng(it.latitude, it.longitude) }
        }
    }

    private fun deliverSuccess(id: Int, routes: List<PlannedRoute>) {
        if (id != requestId) return
        requestId++
        val callback = onSuccess
        onSuccess = null
        onError = null
        if (callback == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) callback(routes)
        else mainHandler.post { callback(routes) }
    }

    private fun deliverError(id: Int, error: RoutePlanError) {
        if (id != requestId) return
        requestId++
        detach()
        val callback = onError
        onSuccess = null
        onError = null
        if (callback == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) callback(error)
        else mainHandler.post { callback(error) }
    }

    private fun detach() {
        mainHandler.removeCallbacksAndMessages(null)
        val listener = listener
        this.listener = null
        if (listener != null) {
            runCatching { navi?.removeAMapNaviListener(listener) }
        }
        resumeCruiseIfNeeded()
    }

    /** 算路和巡航抢同一个导航实例。算的时候先停巡航，结果拿走后再开回去。 */
    private fun pauseCruiseIfNeeded(navi: AMapNavi) {
        if (!RadarAlertController.currentState().active) return
        runCatching { navi.stopAimlessMode() }
        cruisePaused = true
    }

    private fun resumeCruiseIfNeeded() {
        if (!cruisePaused) return
        cruisePaused = false
        if (!RadarAlertController.currentState().active) return
        val activeNavi = navi ?: return
        runCatching {
            activeNavi.setCameraInfoUpdateEnabled(true)
            activeNavi.startGPS(1_000L)
            activeNavi.startAimlessMode(AimLessMode.CAMERA_AND_SPECIALROAD_DETECTED)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}

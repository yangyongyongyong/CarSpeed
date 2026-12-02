package com.thomas.carspeed

import java.util.Locale

internal data class RouteCameraSnapshot(
    val type: Int,
    val speedKmh: Int,
    val latitude: Double,
    val longitude: Double
)

/**
 * 路线方案上的测速雷达怎么汇总。
 * 驾车规划结果里没有车道数，这里只处理电子眼、时间和里程。
 */

internal data class RouteClearStretchMark(
    val latitude: Double,
    val longitude: Double,
    val distanceMeters: Int,
    val label: String,
    val atStart: Boolean
)

internal data class MapScaleBarSpec(
    val widthPx: Int,
    val label: String
)

internal object RoutePlanFormat {
    fun radars(cameras: List<RouteCameraSnapshot>): List<VideoTrackRadar> {
        return RouteRadarMarks.uniqueByLocation(
            cameras.mapNotNull { camera ->
                RouteRadarMarks.fromRouteCamera(
                    routeCameraType = camera.type,
                    speedKmh = camera.speedKmh,
                    latitude = camera.latitude,
                    longitude = camera.longitude,
                    elapsedMs = 0L,
                    roadLayer = ""
                )
            }
        )
    }

    fun summary(radars: List<VideoTrackRadar>): String {
        if (radars.isEmpty()) return "这条路线上没有测速雷达"
        val grouped = RouteRadarMarks.limitSummary(radars.map { it.speedLimit })
            ?.removePrefix("测速 ")
        val count = "测速雷达 ${radars.size} 个"
        return if (grouped.isNullOrBlank()) count else "$count · $grouped"
    }

    fun chip(
        label: String,
        index: Int,
        durationSeconds: Int,
        distanceMeters: Int,
        tollYuan: Int,
        radarCount: Int
    ): String {
        val title = label.trim().ifBlank { "路线 ${index + 1}" }
        val toll = if (tollYuan > 0) " · 收费${tollYuan}元" else ""
        return "$title\n${duration(durationSeconds)} · ${distance(distanceMeters)}$toll\n雷达 $radarCount"
    }

    fun duration(seconds: Int): String {
        val safe = seconds.coerceAtLeast(0)
        if (safe < 60) return "1分钟以内"
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        return when {
            hours > 0 && minutes > 0 -> "${hours}小时${minutes}分"
            hours > 0 -> "${hours}小时"
            else -> "${minutes}分钟"
        }
    }

    fun distance(meters: Int): String {
        val safe = meters.coerceAtLeast(0)
        if (safe < 1000) return "${safe}米"
        val km = safe / 1000.0
        return if (km >= 100.0) {
            "${km.toInt()}公里"
        } else {
            String.format(Locale.US, "%.1f公里", km)
        }
    }

    const val ROUTE_CLEAR_STRETCH_MIN_METERS = 3_000
    private const val MAX_RADAR_ROUTE_OFFSET_METERS = 120.0
    private val SCALE_STEPS_METERS = intArrayOf(
        10, 20, 50, 100, 200, 500,
        1_000, 2_000, 5_000, 10_000, 20_000, 50_000,
        100_000, 200_000, 500_000
    )

    private data class RouteAnchor(
        val atStart: Boolean,
        val latitude: Double,
        val longitude: Double,
        val travelledMeters: Double
    )

    /**
     * 按导航规划路线计算每段「最近 N km 无测速」标注：
     * - 距离按规划路线折线里程计算（而非当前自由行驶道路或直线距离）；
     * - 仅当区间长度严格大于 3 km（3000 米）时生成标注；
     * - 每个标注落在路段起点（起点到首个雷达/终点）或雷达所在处（该雷达到下一雷达/终点）。
     */
    fun clearStretchMarks(
        route: PlannedRoute,
        minGapMeters: Int = ROUTE_CLEAR_STRETCH_MIN_METERS
    ): List<RouteClearStretchMark> {
        if (route.points.size < 2) return emptyList()
        val routeFixes = route.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
        val totalMeters = RouteProgress.cumulativeDistances(routeFixes).lastOrNull() ?: return emptyList()
        if (totalMeters <= minGapMeters) return emptyList()

        val radarAnchors = route.radars.mapNotNull { radar ->
            val hit = RouteProgress.project(routeFixes, RouteProgress.Fix(radar.latitude, radar.longitude))
                ?: return@mapNotNull null
            if (hit.deviationMeters > MAX_RADAR_ROUTE_OFFSET_METERS) return@mapNotNull null
            RouteAnchor(
                atStart = false,
                latitude = radar.latitude,
                longitude = radar.longitude,
                travelledMeters = hit.travelledMeters.coerceIn(0.0, totalMeters)
            )
        }.sortedBy { it.travelledMeters }

        val startPoint = route.points.first()
        val anchors = ArrayList<RouteAnchor>(radarAnchors.size + 1).apply {
            add(RouteAnchor(atStart = true, latitude = startPoint.latitude, longitude = startPoint.longitude, travelledMeters = 0.0))
            addAll(radarAnchors)
        }

        val marks = mutableListOf<RouteClearStretchMark>()
        for (i in anchors.indices) {
            val current = anchors[i]
            val nextTravelled = if (i + 1 < anchors.size) anchors[i + 1].travelledMeters else totalMeters
            val gapMeters = kotlin.math.round(nextTravelled - current.travelledMeters).toInt()
            if (gapMeters > minGapMeters) {
                marks += RouteClearStretchMark(
                    latitude = current.latitude,
                    longitude = current.longitude,
                    distanceMeters = gapMeters,
                    label = clearStretchLabel(gapMeters),
                    atStart = current.atStart
                )
            }
        }
        return marks
    }

    fun clearStretchLabel(distanceMeters: Int): String {
        val tenths = kotlin.math.round(distanceMeters.coerceAtLeast(0) / 100.0).toInt()
        val kmText = if (tenths % 10 == 0) {
            "${tenths / 10}"
        } else {
            "${tenths / 10}.${tenths % 10}"
        }
        return "最近${kmText}km无测速"
    }

    fun chooseScaleBar(metersPerPixel: Float, maxWidthPx: Int, minWidthPx: Int = 24): MapScaleBarSpec? {
        if (!metersPerPixel.isFinite() || metersPerPixel <= 0f || maxWidthPx < minWidthPx) return null
        var bestStep = SCALE_STEPS_METERS.first()
        var bestWidth = (bestStep / metersPerPixel).toInt()
        for (step in SCALE_STEPS_METERS) {
            val width = kotlin.math.round(step / metersPerPixel).toInt()
            if (width <= maxWidthPx) {
                bestStep = step
                bestWidth = width
            } else {
                break
            }
        }
        val clampedWidth = bestWidth.coerceIn(minWidthPx, maxWidthPx)
        val label = if (bestStep >= 1000) "${bestStep / 1000} km" else "$bestStep m"
        return MapScaleBarSpec(widthPx = clampedWidth, label = label)
    }
}

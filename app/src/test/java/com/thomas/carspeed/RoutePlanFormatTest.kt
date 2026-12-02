package com.thomas.carspeed

import org.junit.Assert.assertEquals
import com.amap.api.maps.model.LatLng
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutePlanFormatTest {
    @Test
    fun keeps_speed_cameras_and_groups_their_limits() {
        val radars = RoutePlanFormat.radars(
            listOf(
                RouteCameraSnapshot(RouteRadarMarks.ROUTE_CAMERA_SPEED, 120, 30.1, 120.1),
                RouteCameraSnapshot(RouteRadarMarks.ROUTE_CAMERA_SPEED, 100, 30.2, 120.2),
                RouteCameraSnapshot(RouteRadarMarks.ROUTE_CAMERA_SPEED, 120, 30.3, 120.3),
                RouteCameraSnapshot(1, 80, 30.4, 120.4),
                RouteCameraSnapshot(RouteRadarMarks.ROUTE_CAMERA_INTERVAL_START, 100, 30.5, 120.5)
            )
        )

        assertEquals(4, radars.size)
        assertEquals(
            "测速雷达 4 个 · 100kph×2 · 120kph×2",
            RoutePlanFormat.summary(radars)
        )
        assertFalse(
            RouteRadarMarks.detail(
                cameraType = radars.first().cameraType,
                speedLimit = radars.first().speedLimit,
                roadLayer = radars.first().roadLayer,
                usingDefault = false,
                correctedByDivergence = false
            ).contains("事后查到")
        )
    }

    @Test
    fun empty_route_says_there_is_no_radar() {
        assertEquals("这条路线上没有测速雷达", RoutePlanFormat.summary(emptyList()))
    }

    @Test
    fun chip_shows_time_distance_toll_and_radar_count() {
        assertEquals(
            "速度最快\n1小时20分 · 86.5公里 · 收费25元\n雷达 7",
            RoutePlanFormat.chip(
                label = "速度最快",
                index = 0,
                durationSeconds = 80 * 60,
                distanceMeters = 86_500,
                tollYuan = 25,
                radarCount = 7
            )
        )
        assertEquals(
            "路线 2\n12分钟 · 800米\n雷达 0",
            RoutePlanFormat.chip(
                label = "  ",
                index = 1,
                durationSeconds = 12 * 60,
                distanceMeters = 800,
                tollYuan = 0,
                radarCount = 0
            )
        )
        assertEquals("1分钟以内", RoutePlanFormat.duration(20))
        assertEquals("2小时", RoutePlanFormat.duration(2 * 3600))
        assertEquals("120公里", RoutePlanFormat.distance(120_400))
    }

    @Test
    fun clear_stretch_marks_follow_planned_route_distances_above_3km_at_start_and_radars() {
        // 整条规划路线正北延伸约 11.1 公里（0.10 度）
        val routePoints = listOf(
            LatLng(30.0000, 120.0000),
            LatLng(30.0500, 120.0000),
            LatLng(30.1000, 120.0000)
        )
        // 雷达1在 4.44km（0.04度），雷达2在 6.67km（0.06度），雷达2到终点 4.44km
        val radar1 = VideoTrackRadar(0L, 0L, 30.0400, 120.0000, 4, 80, "")
        val radar2 = VideoTrackRadar(0L, 0L, 30.0600, 120.0000, 4, 100, "")
        val route = PlannedRoute(
            id = 0,
            label = "主线",
            durationSeconds = 600,
            distanceMeters = 11_120,
            tollYuan = 0,
            points = routePoints,
            radars = listOf(radar1, radar2)
        )
        val marks = RoutePlanFormat.clearStretchMarks(route)
        // 起点->雷达1 (~4.4km > 3km), 雷达1->雷达2 (~2.2km <= 3km 不显示), 雷达2->终点 (~4.4km > 3km)
        assertEquals(2, marks.size)
        assertTrue(marks[0].atStart)
        assertEquals(30.0000, marks[0].latitude, 1e-6)
        assertTrue(marks[0].label.startsWith("最近4.") && marks[0].label.endsWith("km无测速"))
        assertFalse(marks[1].atStart)
        assertEquals(30.0600, marks[1].latitude, 1e-6)
        assertTrue(marks[1].label.startsWith("最近4.") && marks[1].label.endsWith("km无测速"))
    }

    @Test
    fun clear_stretch_marks_require_strictly_more_than_3km() {
        // 2.22km 短路线不显示
        val shortRoute = PlannedRoute(
            id = 0,
            label = "短线",
            durationSeconds = 180,
            distanceMeters = 2220,
            tollYuan = 0,
            points = listOf(LatLng(30.0000, 120.0000), LatLng(30.0200, 120.0000)),
            radars = emptyList()
        )
        assertTrue(RoutePlanFormat.clearStretchMarks(shortRoute).isEmpty())
    }

    @Test
    fun scale_bar_selects_readable_metric_steps() {
        val city = RoutePlanFormat.chooseScaleBar(metersPerPixel = 5f, maxWidthPx = 220, minWidthPx = 40)
        assertNotNull(city)
        assertEquals("1 km", city?.label)
        assertEquals(200, city?.widthPx)

        val street = RoutePlanFormat.chooseScaleBar(metersPerPixel = 2f, maxWidthPx = 120, minWidthPx = 30)
        assertNotNull(street)
        assertEquals("200 m", street?.label)
        assertEquals(100, street?.widthPx)
    }
}

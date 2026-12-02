package com.thomas.carspeed

/**
 * 跟着车走，判断「现在跑在规划路线的哪一条上、下一个雷达还有多远、是否已偏航需要重算」。
 *
 * 用户通过本 App 查路线并跳去高德导航时，起点与终点已经交给本 App：
 * 雷达预警改为以当前动态匹配到的规划路线为准，不再按默认重叠道路顶层强行猜测。
 */
internal class PlannedRouteTracker {
    private var state: PlannedRouteStore.State? = null
    private val recentFixes = ArrayList<RouteProgress.Fix>()

    /** 当前判定在走哪条路线。null 表示没有规划路线。 */
    var currentRouteId: Int? = null
        private set

    var travelledMeters: Double = 0.0
        private set

    var deviationMeters: Double = Double.MAX_VALUE
        private set

    /** 连续偏离所有候选路线的定位帧数，用于触发动态重新规划。 */
    var consecutiveOffRouteFixes: Int = 0
        private set

    fun bind(state: PlannedRouteStore.State?) {
        this.state = state
        recentFixes.clear()
        currentRouteId = state?.selectedRouteId
            ?.takeIf { id -> state.routes.any { it.id == id } }
            ?: state?.routes?.firstOrNull()?.id
        travelledMeters = 0.0
        deviationMeters = Double.MAX_VALUE
        consecutiveOffRouteFixes = 0
    }

    fun clear() {
        bind(null)
    }

    fun currentState(): PlannedRouteStore.State? = state

    fun currentRoute(): PlannedRoute? = state?.routes?.firstOrNull { it.id == currentRouteId }

    fun isUsingPlannedRoute(): Boolean = state != null && currentRoute() != null

    /** 当前位置是否稳定贴合在某条规划路线上（未进入连续偏航）。 */
    fun isMatchedOnRoute(): Boolean = isUsingPlannedRoute() && consecutiveOffRouteFixes == 0

    fun shouldRecalculateRoute(minOffRouteFixes: Int = OFF_ROUTE_RECALC_FIXES): Boolean {
        return isUsingPlannedRoute() && consecutiveOffRouteFixes >= minOffRouteFixes
    }

    /**
     * 喂一个 GCJ-02 定位点，实时动态调整当前所属候选路线与里程进度。
     */
    fun onFix(fix: RouteProgress.Fix): PlannedRoute? {
        val current = state ?: return null
        recentFixes += fix
        if (recentFixes.size > TRACK_HISTORY) recentFixes.removeAt(0)
        if (!RouteProgress.hasEnoughTrack(recentFixes)) {
            val activeRoute = currentRoute()
            if (activeRoute != null) {
                val pts = activeRoute.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
                RouteProgress.project(pts, fix)?.let { proj ->
                    travelledMeters = proj.travelledMeters
                    deviationMeters = proj.deviationMeters
                }
            }
            return activeRoute
        }

        val candidates = current.routes.map { route ->
            route.id to route.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
        }
        var best = RouteProgress.bestRoute(candidates, recentFixes)
        if (best == null && consecutiveOffRouteFixes > 0) {
            // 刚刚偏航后又重新回到路线上时，避免历史偏航点拉高最近 6 点平均值，用最近 2 点优先恢复贴合。
            val recovered = RouteProgress.bestRoute(candidates, recentFixes.takeLast(2))
            if (recovered != null) {
                best = recovered
                val tail = recentFixes.takeLast(2)
                recentFixes.clear()
                recentFixes.addAll(tail)
            }
        }
        if (best == null) {
            consecutiveOffRouteFixes++
            val activeRoute = currentRoute()
            if (activeRoute != null) {
                val pts = activeRoute.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
                deviationMeters = RouteProgress.project(pts, fix)?.deviationMeters ?: Double.MAX_VALUE
            }
            return activeRoute
        }

        consecutiveOffRouteFixes = 0
        val active = currentRouteId
        if (active == null || best.routeId == active) {
            adopt(best)
            return currentRoute()
        }
        val activeRoute = current.routes.firstOrNull { it.id == active } ?: return currentRoute()
        val activeFix = activeRoute.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
        val activeProj = RouteProgress.project(activeFix, fix)
        val activeDeviation = activeProj?.deviationMeters ?: Double.MAX_VALUE
        // 只有另一条明显更贴合才切，否则两条路线重合的那一段会来回跳。
        if (RouteProgress.shouldSwitch(activeDeviation, best.deviationMeters)) {
            currentRouteId = best.routeId
            adopt(best)
            return currentRoute()
        }
        if (activeProj != null && activeDeviation <= RouteProgress.MAX_MATCH_METERS) {
            // 还贴在当前路线上，同步更新当前路线的里程和偏离值。
            travelledMeters = activeProj.travelledMeters
            deviationMeters = activeDeviation
        } else {
            adopt(best)
        }
        return currentRoute()
    }

    private fun adopt(best: RouteProgress.Progress) {
        currentRouteId = best.routeId
        travelledMeters = best.travelledMeters
        deviationMeters = best.deviationMeters
    }

    /** 当前路线上还开在前面的雷达，由近到远。 */
    fun radarsAhead(): List<VideoTrackRadar> {
        val route = currentRoute() ?: return emptyList()
        val points = route.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
        return RouteProgress.radarsAhead(route.radars, points, travelledMeters)
    }

    /** 当前路线上还开在前面的雷达及沿路实时距离（米）。 */
    fun radarsAheadWithDistance(): List<RouteProgress.RouteRadarAhead> {
        val route = currentRoute() ?: return emptyList()
        val points = route.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
        return RouteProgress.radarsAheadWithDistance(route.radars, points, travelledMeters)
    }

    fun isPointNearActiveRouteAhead(latitude: Double, longitude: Double): Boolean {
        val route = currentRoute() ?: return false
        val points = route.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
        return RouteProgress.isPointNearRouteAhead(
            routePoints = points,
            point = RouteProgress.Fix(latitude, longitude),
            travelled = travelledMeters
        )
    }

    /**
     * 到下一个雷达的沿路距离（米）。没有雷达时返回 null。
     */
    fun nextRadarMeters(): Int? {
        return radarsAheadWithDistance().firstOrNull()?.aheadMeters
    }

    /** 离终点还有多远，用来判断这趟是不是快到了。 */
    fun remainingMeters(): Int? {
        val route = currentRoute() ?: return null
        val points = route.points.map { RouteProgress.Fix(it.latitude, it.longitude) }
        val total = RouteProgress.cumulativeDistances(points).lastOrNull() ?: return null
        return (total - travelledMeters).coerceAtLeast(0.0).toInt()
    }

    fun hasArrivedAtDestination(
        latitude: Double,
        longitude: Double,
        thresholdMeters: Int = ARRIVAL_THRESHOLD_METERS
    ): Boolean {
        val currentState = state ?: return false
        val directMeters = RouteProgress.distance(
            RouteProgress.Fix(latitude, longitude),
            RouteProgress.Fix(currentState.endLatitude, currentState.endLongitude)
        )
        val remain = remainingMeters()
        val alongArrived = remain != null && remain <= thresholdMeters && travelledMeters >= MIN_TRAVEL_FOR_ARRIVAL_METERS
        return directMeters <= thresholdMeters && (alongArrived || travelledMeters >= MIN_TRAVEL_FOR_ARRIVAL_METERS)
    }

    private companion object {
        const val TRACK_HISTORY = 12
        const val OFF_ROUTE_RECALC_FIXES = 5
        const val ARRIVAL_THRESHOLD_METERS = 100
        const val MIN_TRAVEL_FOR_ARRIVAL_METERS = 100.0
    }
}

package com.thomas.carspeed

/** 测速雷达自动启动/停止的纯规则，便于 JUnit 覆盖，不依赖 Android。 */
internal object RadarTriggerRules {
    enum class Action { NONE, START, STOP }

    data class State(
        /** 当前雷达引擎是否已经在运行。 */
        val active: Boolean = false,
        /** 本轮「连续达到启动车速」的起始时间；0 表示没有在计时。 */
        val fastSinceMs: Long = 0L,
        /** 本轮「连续低于停止车速」的起始时间；0 表示没有在计时。 */
        val slowSinceMs: Long = 0L
    )

    data class Result(
        val state: State,
        val action: Action
    )

    /**
     * @param bluetoothConnected 是否已连接用户选中的车载蓝牙
     * @param speedKmh 当前 GPS 车速；NaN 表示这次定位没有速度字段
     */
    fun evaluate(
        state: State,
        startMode: RadarStartMode,
        bluetoothConnected: Boolean,
        speedKmh: Float,
        nowMs: Long,
        startSpeedKmh: Int,
        startHoldMs: Long,
        stopSpeedKmh: Int,
        stopHoldMs: Long
    ): Result {
        if (startMode == RadarStartMode.ALWAYS) {
            return Result(state.copy(active = true), Action.NONE)
        }
        if (!bluetoothConnected) {
            val action = if (state.active) Action.STOP else Action.NONE
            return Result(State(active = false), action)
        }
        if (speedKmh.isNaN()) {
            return Result(state, Action.NONE)
        }
        val speed = speedKmh.coerceAtLeast(0f)
        if (!state.active) {
            if (speed < startSpeedKmh) {
                return Result(State(active = false), Action.NONE)
            }
            val since = if (state.fastSinceMs > 0L) state.fastSinceMs else nowMs
            return if (nowMs - since >= startHoldMs) {
                Result(State(active = true), Action.START)
            } else {
                Result(State(active = false, fastSinceMs = since), Action.NONE)
            }
        }
        if (speed >= stopSpeedKmh) {
            return Result(State(active = true), Action.NONE)
        }
        val since = if (state.slowSinceMs > 0L) state.slowSinceMs else nowMs
        return if (nowMs - since >= stopHoldMs) {
            Result(State(active = false), Action.STOP)
        } else {
            Result(State(active = true, slowSinceMs = since), Action.NONE)
        }
    }
}

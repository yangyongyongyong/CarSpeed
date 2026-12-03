package com.thomas.carspeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarTriggerRulesTest {
    private val startSpeed = 10
    private val startHoldMs = 5_000L
    private val stopSpeed = 5
    private val stopHoldMs = 60_000L

    @Test
    fun startsOnlyAfterSustainedSpeedWithBluetooth() {
        var state = RadarTriggerRules.State()
        var result = evaluate(state, bluetooth = true, speed = 12f, now = 1_000L)
        assertFalse(result.state.active)
        assertEquals(RadarTriggerRules.Action.NONE, result.action)
        state = result.state
        result = evaluate(state, bluetooth = true, speed = 12f, now = 5_999L)
        assertEquals(RadarTriggerRules.Action.NONE, result.action)
        result = evaluate(result.state, bluetooth = true, speed = 12f, now = 6_000L)
        assertTrue(result.state.active)
        assertEquals(RadarTriggerRules.Action.START, result.action)
    }

    @Test
    fun resetsStartTimerWhenSpeedDropsBeforeThreshold() {
        var result = evaluate(RadarTriggerRules.State(), bluetooth = true, speed = 12f, now = 1_000L)
        result = evaluate(result.state, bluetooth = true, speed = 4f, now = 3_000L)
        assertEquals(0L, result.state.fastSinceMs)
        result = evaluate(result.state, bluetooth = true, speed = 12f, now = 4_000L)
        assertEquals(4_000L, result.state.fastSinceMs)
    }

    @Test
    fun stopsAfterSustainedLowSpeed() {
        val active = RadarTriggerRules.State(active = true)
        var result = evaluate(active, bluetooth = true, speed = 3f, now = 10_000L)
        assertEquals(RadarTriggerRules.Action.NONE, result.action)
        result = evaluate(result.state, bluetooth = true, speed = 3f, now = 69_999L)
        assertEquals(RadarTriggerRules.Action.NONE, result.action)
        result = evaluate(result.state, bluetooth = true, speed = 3f, now = 70_000L)
        assertEquals(RadarTriggerRules.Action.STOP, result.action)
        assertFalse(result.state.active)
    }

    @Test
    fun stopsImmediatelyWhenBluetoothDisconnects() {
        val result = evaluate(RadarTriggerRules.State(active = true), bluetooth = false, speed = 30f, now = 5_000L)
        assertEquals(RadarTriggerRules.Action.STOP, result.action)
        assertFalse(result.state.active)
    }

    @Test
    fun unknownSpeedDoesNotChangeState() {
        val active = RadarTriggerRules.State(active = true)
        val result = evaluate(active, bluetooth = true, speed = Float.NaN, now = 5_000L)
        assertEquals(RadarTriggerRules.Action.NONE, result.action)
        assertEquals(active, result.state)
    }

    private fun evaluate(
        state: RadarTriggerRules.State,
        bluetooth: Boolean,
        speed: Float,
        now: Long
    ) = RadarTriggerRules.evaluate(
        state = state,
        startMode = RadarStartMode.BLUETOOTH_AND_SPEED,
        bluetoothConnected = bluetooth,
        speedKmh = speed,
        nowMs = now,
        startSpeedKmh = startSpeed,
        startHoldMs = startHoldMs,
        stopSpeedKmh = stopSpeed,
        stopHoldMs = stopHoldMs
    )
}

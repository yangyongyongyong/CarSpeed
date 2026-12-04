package com.thomas.carspeed

import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioOutputRouterTokenTest {
    @Test
    fun route_is_released_only_once() {
        val releases = AtomicInteger()
        val token = RouteToken { releases.incrementAndGet() }

        token.release()
        token.release()

        assertEquals(1, releases.get())
    }
}

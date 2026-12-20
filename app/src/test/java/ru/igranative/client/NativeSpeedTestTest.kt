package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class NativeSpeedTestTest {
    @Test fun providerOnly() {
        assertNotNull(speedTestOrigin("https://itv.g-service.ru:8090"))
        assertNull(speedTestOrigin("http://itv.g-service.ru:8090"))
        assertNull(speedTestOrigin("https://itv.g-service.ru:8091"))
        assertNull(speedTestOrigin("https://itv.g-service.ru.evil.example:8090"))
        assertNull(speedTestOrigin("https://itv.g-service.ru:8090/?key=secret"))
        assertNull(speedTestOrigin("https://name@itv.g-service.ru:8090/"))
    }
    @Test fun decimalMegabits() { assertEquals(80.0, speedMbps(10_000_000, 1.0), 0.0001) }
    @Test fun latencyAndJitter() {
        val n = speedNumbers(listOf(10.0, 20.0, 15.0))
        assertEquals(15.0, n.ping, 0.0001)
        assertEquals(7.5, n.jitter, 0.0001)
    }
}

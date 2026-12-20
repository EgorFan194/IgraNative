package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl

class LibreSpeedTestTest {
    @Test fun publicHttpsTargets() {
        assertEquals(setOf("speedtest.g-service.ru"),
            LibreTarget.entries.map { it.base.toHttpUrl().host }.toSet())
        for (target in LibreTarget.entries) {
            val url = target.base.toHttpUrl()
            assertTrue(url.isHttps)
            assertEquals("/backend/", url.encodedPath)
            assertEquals("/backend/garbage.php", url.newBuilder().addPathSegment(target.download).build().encodedPath)
            assertEquals("/backend/empty.php", url.newBuilder().addPathSegment(target.empty).build().encodedPath)
            assertNull(url.query)
            assertEquals("", url.username)
            assertEquals("", url.password)
            assertFalse(target.download.contains("/"))
            assertFalse(target.empty.contains("/"))
        }
    }

    @Test fun fixedTrafficBudgets() {
        assertEquals(2L * 1024 * 1024 * 1024, 2 * LibreSpeedTest.NORMAL_PHASE_BYTES)
        assertEquals(8L * 1024 * 1024 * 1024, 2 * LibreSpeedTest.HIGH_PHASE_BYTES)
    }

    @Test fun highSpeedCalculation() {
        assertEquals(1000.0, speedMbps(125_000_000, 1.0), 0.00001)
        assertEquals(10000.0, speedMbps(1_250_000_000, 1.0), 0.00001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidConnectionCount() { LibreSpeedTest(32) }
}

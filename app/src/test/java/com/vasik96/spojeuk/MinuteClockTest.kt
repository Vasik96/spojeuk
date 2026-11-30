package com.vasik96.spojeuk

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class MinuteClockTest {
    private fun t(h: Int, m: Int, s: Int = 0, ms: Int = 0) = LocalDateTime.of(2026, 11, 30, h, m, s, ms * 1_000_000)

    @Test fun nextMinuteDelay() {
        assertEquals(60_030L, msToNextMinute(t(15, 55, 0)))
        assertEquals(30_030L, msToNextMinute(t(15, 55, 30)))
        assertEquals(530L, msToNextMinute(t(15, 55, 59, 500)))
        assertEquals(60_030L, msToNextMinute(t(23, 59, 0)))   // přes půlnoc
    }

    @Test fun minutesMatchWallClockDifference() {
        val dep = t(16, 6)
        assertEquals(11L, minutesUntil(t(15, 55, 0), dep))
        assertEquals(11L, minutesUntil(t(15, 55, 30), dep))
        assertEquals(11L, minutesUntil(t(15, 55, 59), dep))
        assertEquals(10L, minutesUntil(t(15, 56, 0), dep))     // hned se změnou minuty
        assertEquals(1L, minutesUntil(t(16, 5, 59), dep))
        assertEquals(0L, minutesUntil(t(16, 6, 0), dep))
        assertEquals(0L, minutesUntil(t(16, 6, 30), dep))
        assertEquals(-1L, minutesUntil(t(16, 7, 0), dep))
    }
}

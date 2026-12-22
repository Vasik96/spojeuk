package com.vasik96.spojeuk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationFilterTest {

    private val filter = LocationFilter()
    private fun fix(northM: Double, accuracy: Float, sec: Long) =
        filter.accept(50.0 + northM / 111_195.0, 14.0, accuracy, sec * 1000)

    @Test
    fun suddenJumpAcrossRiverIsIgnored() {
        assertTrue(fix(0.0, 8f, 0))
        assertFalse(fix(300.0, 20f, 1))
        assertFalse(fix(10.0, 300f, 2))
        assertTrue(fix(5.0, 8f, 3))
    }

    @Test
    fun normalMovementPasses() {
        for (s in 0L..10L) assertTrue(fix(s * 20.0, 10f, s))
    }

    @Test
    fun repeatedNewPlaceIsEventuallyBelieved() {
        assertTrue(fix(0.0, 10f, 0))
        for (s in 1L..3L) assertFalse(fix(2_000.0, 10f, s))
        assertTrue(fix(2_000.0, 10f, 4))
    }
}

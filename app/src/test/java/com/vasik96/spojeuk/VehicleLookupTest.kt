package com.vasik96.spojeuk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleLookupTest {

    private val ref = TripRef(cis = "592001", trip = "12", line = "1", boardLat = null, boardLng = null, tid = 7)

    private fun bus(tid: Int, trip: String, match: TripMatch) = Vehicle(
        source = "duk", lat = 50.0, lng = 14.0, line = "1", delay = 0, observedAtMs = 0L, id = 1,
        cis = "592001", trip = trip, tid = tid, tripMatch = match,
    )

    @Test
    fun exactlyPairedToAnotherTripIsNotAnEstimate() {
        assertTrue(pairedWithOtherTrip(bus(tid = 6, trip = "10", match = TripMatch.EXACT), ref))
    }

    @Test
    fun sameTripOrGuessedPairingStaysAvailable() {
        assertFalse(pairedWithOtherTrip(bus(tid = 7, trip = "12", match = TripMatch.EXACT), ref))
        assertFalse(pairedWithOtherTrip(bus(tid = 6, trip = "10", match = TripMatch.HEURISTIC), ref))
    }
}

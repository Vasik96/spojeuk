package com.vasik96.spojeuk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vozy na jednom místě za sebou: stejné chování jako label-spread.js na webu. */
class LabelSpreadTest {
    private class R(val ox: FloatArray, val oy: FloatArray, val z: IntArray)

    private fun run(pts: List<Pair<Double, Double>>): R {
        val n = pts.size
        val ox = FloatArray(n); val oy = FloatArray(n); val z = IntArray(n)
        LabelSpread.spread(
            n, DoubleArray(n) { pts[it].first }, DoubleArray(n) { pts[it].second },
            DoubleArray(n) { 20.0 }, DoubleArray(n) { 10.0 }, 5.0, 15.0, ox, oy, z,
        )
        return R(ox, oy, z)
    }

    @Test fun lonelyAndTouchingLabelsStay() {
        val r = run(listOf(0.0 to 0.0, 100.0 to 0.0, 0.0 to 100.0, 30.0 to 100.0))
        assertTrue(r.ox.all { it == 0f } && r.oy.all { it == 0f } && r.z.all { it == 0 })
    }

    @Test fun trainsAtOnePlaceStackBehindEachOther() {
        val pts = listOf(50.0 to 52.0, 50.0 to 50.0, 51.0 to 51.0)
        val r = run(pts)
        val y = pts.indices.map { pts[it].second + r.oy[it] }
        val x = pts.indices.map { pts[it].first + r.ox[it] }
        assertTrue(y.max() - y.min() <= 15)
        assertEquals(1, x.toSet().size)
        assertEquals(listOf(2, 0, 1), r.z.toList())   // nejvýš původně = vzadu
        assertTrue(y[1] < y[2] && y[2] < y[0])
    }

    @Test fun denseZoomedOutMapDoesNotChainIntoGrid() {
        val pts = (0 until 40).flatMap { i -> (0 until 40).map { j -> i * 15.0 to j * 25.0 } }
        val r = run(pts)
        assertTrue(r.ox.all { it == 0f } && r.oy.all { it == 0f })
    }
}

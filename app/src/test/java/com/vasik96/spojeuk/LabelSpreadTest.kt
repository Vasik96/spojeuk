package com.vasik96.spojeuk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** Rozestoupení štítků: stejné chování jako label-spread.js na webu. */
class LabelSpreadTest {
    private class R(val x: DoubleArray, val y: DoubleArray)

    private fun run(pts: List<Pair<Double, Double>>): R {
        val n = pts.size
        val x = DoubleArray(n) { pts[it].first }
        val y = DoubleArray(n) { pts[it].second }
        val ox = FloatArray(n); val oy = FloatArray(n)
        LabelSpread.spread(n, x, y, DoubleArray(n) { 20.0 }, DoubleArray(n) { 10.0 }, 2.0, ox, oy)
        return R(DoubleArray(n) { x[it] + ox[it] }, DoubleArray(n) { y[it] + oy[it] })
    }

    private fun overlap(r: R, i: Int, j: Int) = abs(r.x[i] - r.x[j]) < 40 && abs(r.y[i] - r.y[j]) < 20

    private fun assertNoOverlap(r: R) {
        for (i in r.x.indices) for (j in i + 1 until r.x.size) assertFalse("$i × $j", overlap(r, i, j))
    }

    @Test fun lonelyLabelsStay() {
        val r = run(listOf(0.0 to 0.0, 100.0 to 0.0, 0.0 to 100.0))
        assertEquals(listOf(0.0, 100.0, 0.0), r.x.toList())
        assertEquals(listOf(0.0, 0.0, 100.0), r.y.toList())
    }

    @Test fun trainsAtOnePointSpreadAroundCentre() {
        val r = run(listOf(50.0 to 50.0, 50.0 to 50.0, 52.0 to 51.0))
        assertNoOverlap(r)
        assertTrue(abs(r.x.average() - 50.7) < 1.5 && abs(r.y.average() - 50.3) < 1.5)
        for (y in r.y) assertTrue("jen o kousek", abs(y - 50) <= 25)
    }

    @Test fun busesAtTerminusStayClose() {
        val pts = (0 until 8).map { (200.0 + (it % 3) * 4) to (200.0 + (it / 3) * 3) } + (240.0 to 205.0)
        val r = run(pts)
        assertNoOverlap(r)
        for (i in r.x.indices) assertTrue("${r.x[i]},${r.y[i]}", hypot(r.x[i] - 205, r.y[i] - 203) < 80)
    }
}

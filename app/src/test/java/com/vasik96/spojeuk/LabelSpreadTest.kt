package com.vasik96.spojeuk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

/** Vozy na jednom místě za sebou: stejné chování jako label-spread.js na webu. */
class LabelSpreadTest {
    // metry → světové souřadnice 0..1 kolem Ústí (50,66° s. š.); y roste k jihu
    private val w = 40_075_016.0 * cos(Math.toRadians(50.66))
    private fun at(mx: Double, my: Double) = (0.54 + mx / w) to (0.34 + my / w)

    private fun run(pts: List<Pair<Double, Double>>): Pair<FloatArray, IntArray> {
        val n = pts.size
        val dy = FloatArray(n); val z = IntArray(n)
        LabelSpread.stack(n, DoubleArray(n) { pts[it].first }, DoubleArray(n) { pts[it].second }, 5.0, 15.0, dy, z)
        return dy to z
    }

    @Test fun farApartNoStack() {
        val (dy, z) = run(listOf(at(0.0, 0.0), at(200.0, 0.0), at(0.0, 200.0)))
        assertTrue(dy.all { it == 0f } && z.all { it == 0 })
    }

    @Test fun trainsAtStationStackBehindEachOther() {
        val (dy, z) = run(listOf(at(0.0, 20.0), at(5.0, 0.0), at(10.0, 10.0)))
        assertEquals(listOf(2, 0, 1), z.toList())
        assertEquals(listOf(5f, -5f, 0f), dy.toList())
    }

    @Test fun manyAtOnePointSmallAndDenseCityNotMerged() {
        val (one, _) = run(List(12) { at(0.0, 0.0) })
        assertTrue(one.all { abs(it) <= 8f })
        val city = (0 until 30).flatMap { i -> (0 until 30).map { j -> at(i * 150.0, j * 150.0) } }
        assertTrue(run(city).first.all { it == 0f })
    }
}

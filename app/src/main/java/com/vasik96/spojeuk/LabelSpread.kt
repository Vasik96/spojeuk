package com.vasik96.spojeuk

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Vozy na stejném místě (vlaky ve stanici, autobusy na točně) "za sebou" jako balíček karet. Stejný algoritmus
 * jako label-spread.js na webu.
 *
 * Štítky, jejichž středy jsou skoro na sobě, se překrývají dál, jen každý další je o pár pixelů níž: je vidět,
 * že jich tam je víc, a všechny zůstávají na svém místě (nic se nepřichytává k silnici ani nerozjíždí do mřížky).
 * Skupinu tvoří jen vozy opravdu na jednom místě, sousední štítky se neřetězí. Ťuknutí na balíček nabídne výběr
 * ze všech jeho vozů.
 */
object LabelSpread {
    /**
     * [x]/[y] středy a [hw]/[hh] poloviční rozměry prvních [n] štítků (px obrazovky, y dolů), [step] posun dalšího
     * štítku v balíčku a [maxShift] nejvyšší výška balíčku (px). Do [outX]/[outY] zapíše posuny v celých px,
     * do [outZ] pořadí kreslení v balíčku (0 = vzadu, kreslit dřív; osamocené 0).
     */
    fun spread(
        n: Int, x: DoubleArray, y: DoubleArray, @Suppress("UNUSED_PARAMETER") hw: DoubleArray, hh: DoubleArray,
        step: Double, maxShift: Double, outX: FloatArray, outY: FloatArray, outZ: IntArray,
    ) {
        for (i in 0 until n) { outX[i] = 0f; outY[i] = 0f; outZ[i] = 0 }
        if (n < 2) return
        val parent = IntArray(n) { it }
        fun find(a: Int): Int {
            var i = a
            while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i] }
            return i
        }
        // "stejné místo": středy blíž než polovina výšky štítku (vodorovně o kousek víc), přes mřížku
        var cell = 4.0
        for (i in 0 until n) cell = max(cell, hh[i] * 2)
        val grid = HashMap<Long, IntList>()
        for (i in 0 until n) {
            val cx = floor(x[i] / cell).toLong()
            val cy = floor(y[i] / cell).toLong()
            for (gx in cx - 1..cx + 1) for (gy in cy - 1..cy + 1) {
                val l = grid[gx * 1_000_003L + gy] ?: continue
                for (k in 0 until l.size) {
                    val j = l[k]
                    val lim = min(hh[i], hh[j])
                    if (abs(x[i] - x[j]) < lim * 1.5 && abs(y[i] - y[j]) < lim) {
                        val a = find(i); val b = find(j)
                        if (a != b) parent[b] = a
                    }
                }
            }
            grid.getOrPut(cx * 1_000_003L + cy) { IntList() }.add(i)
        }

        val groups = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList(1) }.add(i)
        for (g in groups.values) {
            if (g.size < 2) continue
            // shora dolů (stabilně): vzadu horní vůz, vepředu dolní
            g.sortWith(compareBy<Int>({ y[it] }, { x[it] }, { it }))
            var cx = 0.0; var cy = 0.0
            for (i in g) { cx += x[i]; cy += y[i] }
            cx /= g.size; cy /= g.size
            val st = min(step, maxShift / (g.size - 1))
            for ((k, i) in g.withIndex()) {
                outX[i] = (cx - x[i]).roundToInt().toFloat()
                outY[i] = (cy + (k - (g.size - 1) / 2.0) * st - y[i]).roundToInt().toFloat()
                outZ[i] = k
            }
        }
    }
}

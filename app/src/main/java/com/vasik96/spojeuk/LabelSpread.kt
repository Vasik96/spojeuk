package com.vasik96.spojeuk

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Vozy na stejném místě (vlaky ve stanici, autobusy na točně) "za sebou" jako balíček karet. Stejný algoritmus
 * jako label-spread.js na webu.
 *
 * Skupina se pozná podle skutečné polohy (pevné měřítko [STACK_ZOOM], ~50 m), ne podle obrazovky: při zoomování
 * se balíček nerozpadá ani nehýbe. Každý další vůz v balíčku je o pár dp níž (jen svisle, vozy se nestahují
 * k sobě), takže je vidět, že jich tam je víc. Ťuknutí na balíček nabídne výběr ze všech jeho vozů.
 */
object LabelSpread {
    const val STACK_ZOOM = 15.0      // měřítko "stejného místa" (zoom MapLibre / webu, svět 512 px)
    private const val NEAR_Y = 10.0  // px při STACK_ZOOM (~50 m): blíž = stejné místo
    private const val NEAR_X = 15.0  // (~70 m)

    /**
     * [wx]/[wy] světové souřadnice prvních [n] vozů (0..1, Web Mercator), [step] posun dalšího vozu v balíčku
     * a [maxShift] nejvyšší výška balíčku (px obrazovky). Do [outY] zapíše svislý posun (dolů, celé px), do [outZ]
     * pořadí kreslení v balíčku (0 = vzadu, kreslit dřív); osamocené 0.
     */
    fun stack(n: Int, wx: DoubleArray, wy: DoubleArray, step: Double, maxShift: Double, outY: FloatArray, outZ: IntArray) {
        for (i in 0 until n) { outY[i] = 0f; outZ[i] = 0 }
        if (n < 2) return
        val ws = 512.0 * 2.0.pow(STACK_ZOOM)
        val parent = IntArray(n) { it }
        fun find(a: Int): Int {
            var i = a
            while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i] }
            return i
        }
        val cell = 2 * NEAR_X
        val grid = HashMap<Long, IntList>()
        for (i in 0 until n) {
            val x = wx[i] * ws
            val y = wy[i] * ws
            val cx = floor(x / cell).toLong()
            val cy = floor(y / cell).toLong()
            for (gx in cx - 1..cx + 1) for (gy in cy - 1..cy + 1) {
                val l = grid[gx * 1_000_003L + gy] ?: continue
                for (k in 0 until l.size) {
                    val j = l[k]
                    if (abs(x - wx[j] * ws) < NEAR_X && abs(y - wy[j] * ws) < NEAR_Y) {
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
            // severněji vzadu (stabilně): vzadu horní vůz, vepředu dolní
            g.sortWith(compareBy<Int>({ wy[it] }, { wx[it] }, { it }))
            val st = min(step, maxShift / (g.size - 1))
            for ((k, i) in g.withIndex()) {
                outY[i] = ((k - (g.size - 1) / 2.0) * st).roundToInt().toFloat()
                outZ[i] = k
            }
        }
    }
}

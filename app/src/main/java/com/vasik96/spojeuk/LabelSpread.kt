package com.vasik96.spojeuk

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Rozestoupení překrývajících se štítků vozidel (vlaky ve stanici, autobusy na točně). Stejný algoritmus jako
 * label-spread.js na webu.
 *
 * Pracuje jen v pixelech obrazovky: štítky, které se překrývají, se naskládají těsně vedle sebe kolem jejich
 * společného středu. Nic se nepřichytává k silnici ani trati, takže vozy na konečné zůstanou na konečné, jen
 * čitelně. Posun je nejmenší možný a po přiblížení (kdy se štítky nepřekrývají) zmizí.
 */
object LabelSpread {
    private const val ROUNDS = 4   // kolikrát se ještě slučují skupiny, které se po rozestoupení překryly s jinými

    /**
     * [x]/[y] středy a [hw]/[hh] poloviční rozměry prvních [n] štítků (px obrazovky, y dolů), [gap] mezera mezi
     * rozestoupenými. Do [outX]/[outY] zapíše posuny v celých px (0 = štítek zůstává na místě).
     */
    fun spread(
        n: Int, x: DoubleArray, y: DoubleArray, hw: DoubleArray, hh: DoubleArray, gap: Double,
        outX: FloatArray, outY: FloatArray,
    ) {
        for (i in 0 until n) { outX[i] = 0f; outY[i] = 0f }
        if (n < 2) return
        val parent = IntArray(n) { it }
        fun find(a: Int): Int {
            var i = a
            while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i] }
            return i
        }
        var cell = 8.0
        for (i in 0 until n) cell = max(cell, max(2 * hw[i] + gap, 2 * hh[i] + gap))

        // dvojice překrývajících se štítků přes mřížku (stovky vozů: ne každý s každým)
        val grid = HashMap<Long, IntList>()
        fun overlapPairs(px: DoubleArray, py: DoubleArray): IntList {
            grid.clear()
            val pairs = IntList()
            for (i in 0 until n) {
                val cx = floor(px[i] / cell).toLong()
                val cy = floor(py[i] / cell).toLong()
                for (gx in cx - 1..cx + 1) for (gy in cy - 1..cy + 1) {
                    val l = grid[gx * 1_000_003L + gy] ?: continue
                    for (k in 0 until l.size) {
                        val j = l[k]
                        if (abs(px[i] - px[j]) < hw[i] + hw[j] + gap / 2 && abs(py[i] - py[j]) < hh[i] + hh[j] + gap / 2) {
                            pairs.add(i); pairs.add(j)
                        }
                    }
                }
                grid.getOrPut(cx * 1_000_003L + cy) { IntList() }.add(i)
            }
            return pairs
        }

        fun layout() {
            val groups = HashMap<Int, ArrayList<Int>>()
            for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList(2) }.add(i)
            for (g in groups.values) {
                if (g.size < 2) { outX[g[0]] = 0f; outY[g[0]] = 0f; continue }
                // pořadí podle polohy (shora dolů, zleva doprava): rozestoupené štítky drží vzájemnou polohu vozů
                g.sortWith(compareBy<Int>({ y[it] }, { x[it] }, { it }))
                var cx = 0.0; var cy = 0.0; var w = 0.0; var h = 0.0
                for (i in g) { cx += x[i]; cy += y[i]; w = max(w, 2 * hw[i]); h = max(h, 2 * hh[i]) }
                cx /= g.size; cy /= g.size
                // štítky jsou širší než vysoké: do 3 pod sebe, víc do mřížky blízké čtverci
                val cols = if (g.size <= 3) 1 else ceil(sqrt(g.size * h / w)).toInt()
                val rows = (g.size + cols - 1) / cols
                val cw = w + gap; val ch = h + gap
                for ((k, i) in g.withIndex()) {
                    val row = k / cols
                    val inRow = minOf(cols, g.size - row * cols)
                    val col = k % cols
                    val sx = cx + (col - (inRow - 1) / 2.0) * cw
                    val sy = cy + (row - (rows - 1) / 2.0) * ch
                    outX[i] = (sx - x[i]).roundToInt().toFloat()
                    outY[i] = (sy - y[i]).roundToInt().toFloat()
                }
            }
        }

        var pairs = overlapPairs(x, y)
        if (pairs.size == 0) return
        val px = DoubleArray(n)
        val py = DoubleArray(n)
        var r = 0
        while (r < ROUNDS && pairs.size > 0) {
            var k = 0
            while (k < pairs.size) { val a = find(pairs[k]); val b = find(pairs[k + 1]); if (a != b) parent[b] = a; k += 2 }
            layout()
            // po rozestoupení se skupina mohla překrýt se sousední: sloučit a rozložit znovu
            for (i in 0 until n) { px[i] = x[i] + outX[i]; py[i] = y[i] + outY[i] }
            val again = overlapPairs(px, py)
            pairs = IntList()
            k = 0
            while (k < again.size) { if (find(again[k]) != find(again[k + 1])) { pairs.add(again[k]); pairs.add(again[k + 1]) }; k += 2 }
            r++
        }
    }
}

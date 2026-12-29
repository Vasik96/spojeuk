package com.vasik96.spojeuk

import kotlin.math.hypot

// Stojící vlaky u zastávky, které leží (skoro) na sobě, dostanou místa za sebou po své trati. Čisté počítání v metrech:
// nezávisí na zoomu, na tom, co je v záběru, ani na vybraném voze, takže se při ovládání mapy nic nemění.

internal const val SLOT_GAP_M = 35.0      // rozestup: od přiblížení na nádraží jsou štítky vedle sebe
private const val STOP_REACH_M = 400.0    // „u zastávky“: takhle daleko po trati
private const val MOVE_M = 30.0           // o tolik se poloha musí změnit, aby se vlak bral jako jedoucí…
private const val MOVE_HOLD_MS = 30_000L  // …a takhle dlouho se tak bere
private const val MAX_STEPS = 30

internal interface SlotTrack {
    /** Vzdálenost po trati nejblíž bodu, null = bod na trati neleží. */
    fun project(x: Double, y: Double): Double?
    /** Bod na trati; [s] mimo trať se ořízne na konec. */
    fun at(s: Double): Pair<Double, Double>
    fun nearStop(s: Double, reach: Double): Boolean
    val length: Double
}

internal class SlotTrain(val key: String, val x: Double, val y: Double)

/** Místo vlaku: posun [along] po trati a jemu odpovídající posun [dx]/[dy] v metrech. */
internal class Slot(val along: Double, val dx: Double, val dy: Double)

internal class TrainSlots {
    private class Seen(var x: Double, var y: Double) { var movedAt: Long? = null }
    private val seen = HashMap<String, Seen>()
    private var slots: Map<String, Slot> = emptyMap()

    private fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>) = hypot(a.first - b.first, a.second - b.second)

    /**
     * Skupiny stojících vlaků, kterým je potřeba přidělit místa (jen pro ně se načítají trasy): vlaky blíž než
     * [SLOT_GAP_M] od sebe a ty, které už místo mají (to jim zůstává, dokud nevyjedou).
     */
    fun groups(trains: List<SlotTrain>, now: Long): List<List<SlotTrain>> {
        for (t in trains) {
            val s = seen.getOrPut(t.key) { Seen(t.x, t.y) }
            if (hypot(t.x - s.x, t.y - s.y) > MOVE_M) { s.x = t.x; s.y = t.y; s.movedAt = now }
        }
        seen.keys.retainAll(trains.mapTo(HashSet()) { it.key })
        val still = trains.filter { t -> seen.getValue(t.key).movedAt.let { it == null || now - it >= MOVE_HOLD_MS } }
            .sortedBy { it.key }
        val parent = IntArray(still.size) { it }
        fun find(i: Int): Int = if (parent[i] == i) i else find(parent[i]).also { parent[i] = it }
        for (i in still.indices) for (j in 0 until i) {
            if (hypot(still[i].x - still[j].x, still[i].y - still[j].y) < SLOT_GAP_M) parent[find(i)] = find(j)
        }
        return still.indices.groupBy { find(it) }.values
            .map { g -> g.map { still[it] } }
            .filter { g -> g.size > 1 || slots.containsKey(g[0].key) }
    }

    /** Přidělí místa. [track] = vlastní trasa vlaku (null = neznámá, půjčí si trasu vlaku ze skupiny). */
    fun place(groups: List<List<SlotTrain>>, track: (String) -> SlotTrack?): Map<String, Slot> {
        val out = HashMap<String, Slot>()
        val placed = ArrayList<Pair<Double, Double>>()
        // kdo už místo má, je na řadě první
        val ordered = groups.map { g -> g.sortedWith(compareBy<SlotTrain> { !slots.containsKey(it.key) }.thenBy { it.key }) }
            .sortedWith(compareBy<List<SlotTrain>> { !slots.containsKey(it[0].key) }.thenBy { it[0].key })
        for (g in ordered) {
            for (t in g) {
                var tr = track(t.key)
                var s = tr?.project(t.x, t.y)
                if (s == null) {
                    tr = null
                    for (o in g) {
                        val other = track(o.key) ?: continue
                        s = other.project(t.x, t.y) ?: continue
                        tr = other
                        break
                    }
                }
                val line = tr
                val here = t.x to t.y
                if (line == null || s == null || !line.nearStop(s, STOP_REACH_M)) { placed.add(here); continue }
                val base = line.at(s)
                fun slot(d: Double): Slot {
                    val p = line.at(s + d)
                    return Slot(d, p.first - base.first, p.second - base.second)
                }
                fun free(c: Slot) = placed.all { dist(it, (t.x + c.dx) to (t.y + c.dy)) >= SLOT_GAP_M * 0.9 }
                val previous = slots[t.key]?.let { slot(it.along) }?.takeIf { free(it) }
                val chosen = previous ?: slot(0.0).takeIf { free(it) }
                    ?: (1..MAX_STEPS).asSequence()
                        .flatMap { sequenceOf(-it * SLOT_GAP_M, it * SLOT_GAP_M) }   // přednost dozadu
                        .filter { s + it >= 0.0 && s + it <= line.length }
                        .map { slot(it) }
                        .firstOrNull { free(it) }
                    ?: slot(0.0)
                out[t.key] = chosen
                placed.add((t.x + chosen.dx) to (t.y + chosen.dy))
            }
        }
        slots = out
        return out
    }
}

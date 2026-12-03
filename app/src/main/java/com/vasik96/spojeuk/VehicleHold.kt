package com.vasik96.spojeuk

/**
 * Krátké podržení vozu, který na chvíli vypadl z dat (jedna dvě odpovědi serveru bez něj: výpadek zdroje, slučování
 * zdrojů, držené polohy DÚK). Bez toho vůz na mapě zmizel (doznění) a za pár sekund se objevil znovu a dojížděl
 * na skutečnou polohu: sledovaný autobus „na chvíli zmizel a pak se zaškobrtnutím vrátil“.
 *
 * Drží se jen vozy se stabilním uid ([hasStableUid]): u uid podle polohy nejde poznat, že je to tentýž vůz, a podržená
 * kopie by se zdvojila s „novým“ vozem. Podržený vůz zůstává tam, kde ho data naposledy ukázala (pohyb dojede k té
 * poloze a počká); do [holdMs] se buď vrátí a pokračuje plynule, nebo zmizí jako dřív.
 *
 * Jen pro vykreslení mapy: vyhledávání, detail a sledování cesty dál vidí přesně odpověď serveru.
 */
internal class VehicleHold(private val holdMs: Long = HOLD_MS) {
    private class Seen(var v: Vehicle, var atMs: Long)

    private val seen = HashMap<String, Seen>()

    /** Poslední [apply] některý vůz podržel (volat znovu, ať podržení vyprší i bez nových dat). */
    @Volatile
    var holding = false
        private set

    /**
     * [list] doplněný o vozy, které v něm teď chybí, ale byly vidět před méně než [holdMs]. [disabled] = zdroje vypnuté
     * v nastavení: vůz jen z nich se nedrží (vypnutí má zmizet hned).
     */
    @Synchronized
    fun apply(list: List<Vehicle>, nowMs: Long, disabled: Set<String> = emptySet()): List<Vehicle> {
        // prázdná odpověď = server dlouho nedostupný / všechny zdroje vypnuté: mapa se má vyprázdnit, ne držet
        if (list.isEmpty()) { seen.clear(); holding = false; return list }
        val present = HashSet<String>(list.size * 2)
        for (v in list) {
            if (!v.hasStableUid()) continue
            present += v.uid
            val s = seen[v.uid]
            if (s == null) seen[v.uid] = Seen(v, nowMs) else { s.v = v; s.atMs = nowMs }
        }
        var held: ArrayList<Vehicle>? = null
        val it = seen.entries.iterator()
        while (it.hasNext()) {
            val (uid, s) = it.next()
            if (uid in present) continue
            val v = s.v
            if (nowMs - s.atMs > holdMs || v.sources.ifEmpty { listOf(v.source) }.all { it in disabled }) {
                it.remove()
                continue
            }
            (held ?: ArrayList<Vehicle>().also { held = it }) += v
        }
        val extra = held ?: run { holding = false; return list }
        // Tentýž vůz pod jiným uid (server ho přejmenoval, nebo ho teď hlásí jen druhý zdroj): nezdvojovat a starý uid
        // zapomenout, jinak by se při dalším výpadku podržel starý i nový. Podle čísla vozu jen v rámci zdroje: čísla
        // se mezi zdroji opakují (Ústí 834 i Děčín 834). Napříč zdroji jen tentýž spoj a linka nedaleko.
        fun same(a: Vehicle, b: Vehicle): Boolean {
            if (a.source == b.source && (
                    (a.id != 0 && a.id == b.id) ||
                        (a.cis.isNotBlank() && a.trip.isNotBlank() && a.cis == b.cis && a.trip == b.trip))
            ) return true
            val sameTrip = (a.tid != 0 && a.tid == b.tid) ||
                (a.cis.isNotBlank() && a.trip.isNotBlank() && a.cis == b.cis && a.trip == b.trip)
            return sameTrip && a.line == b.line && Geo.distanceM(a.lat, a.lng, b.lat, b.lng) < CROSS_SOURCE_SAME_M
        }
        extra.removeAll { h ->
            list.any { same(h, it) }.also { if (it) seen.remove(h.uid) }
        }
        holding = extra.isNotEmpty()
        return if (extra.isEmpty()) list else list + extra
    }

    @Synchronized
    fun clear() = seen.clear()

    companion object {
        /**
         * Naměřeno (12 odpovědí po 6 s, 2026-12-03): SŽ a krajské zdroje z odpovědi nevypadávají (server polohy drží
         * sám, DÚK až 10 min), PID vozy vypadávají na 1–9 odpovědí (až ~55 s). Delší držení by vůz, který opravdu
         * skončil jízdu, nechalo stát na mapě.
         */
        const val HOLD_MS = 60_000L
        /** Tentýž spoj a linka z jiného zdroje do takové vzdálenosti je tentýž vůz. */
        const val CROSS_SOURCE_SAME_M = 1_000.0
    }
}

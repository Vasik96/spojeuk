package com.vasik96.spojeuk

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

// ───────────────────────── přiřazení vozu ke spoji ─────────────────────────

/**
 * Jak daleko od zastávky spoje vůz ještě smí být. Stanice metra jsou ~1 km od sebe (mezi nimi bývá souprava
 * přes 400 m od nejbližší), meziměstské autobusy jezdí dlouhé úseky bez zastávek.
 */
internal fun maxStopDistance(v: Vehicle): Double =
    if (v.mode == "metro" || (v.source == SourceIds.PID && isMetroLine(v.line))) 1_500.0 else 700.0

data class TripMatchResult(val tid: Int, val exact: Boolean)

/** Strategie, jak z polohy vozu zjistit spoj z jízdního řádu. Každý zdroj si vybírá svou. */
fun interface TripMatcher {
    fun match(v: Vehicle, tt: Timetable): TripMatchResult?
}

object TripMatchers {
    /** Zdroj dává přesné číslo spoje (ČIS cis + trip). */
    val byCisNumber = TripMatcher { v, tt ->
        tt.findTripId(v.cis, v.trip)?.let { TripMatchResult(it, exact = true) }
    }

    val byCisOrTrain = TripMatcher { v, tt ->
        if (v.train) byTrainNumber.match(v, tt) else byCisNumber.match(v, tt)
    }

    /** Vlaky: zdroj dává číslo vlaku (SŽ `tn`) ve `v.cis`; spojí se s vlakem z CZPTT. */
    val byTrainNumber = TripMatcher { v, tt ->
        tt.findTrainTripId(v.cis)?.let { TripMatchResult(it, exact = true) }
    }

    /**
     * Varianta vlaku (číslo + 100 000…, R 101322), která v jízdním řádu není: spoj původního čísla (1322), když
     * dnes jede, jinak spoj stejné linky (R14) podle polohy a času. Odhad, ne přesná shoda.
     */
    val byTrainVariant = TripMatcher { v, tt ->
        val base = TrainVariants.baseTrainNo(v.cis) ?: return@TripMatcher null
        tt.findTrainTripId(base)?.let { return@TripMatcher TripMatchResult(it, exact = false) }
        val line = tt.trainLine(v.cis)?.takeUnless { TrainVariants.isRaw(it) } ?: return@TripMatcher null
        // cíl ze SŽ se píše jinak než v JŘ ("Ústí n.L. hl.n."), směr pozná postup po trase
        tt.locator.matchByPosition(v.copy(line = line, destination = ""), emptyList())?.let { TripMatchResult(it, exact = false) }
    }

    /** Zdroj číslo spoje nezná: hádá se podle linky, polohy u zastávky, času, směru a cíle. */
    fun byPosition(agencyKeywords: List<String> = emptyList()) = TripMatcher { v, tt ->
        tt.locator.matchByPosition(v, agencyKeywords)?.let { TripMatchResult(it, exact = false) }
    }
}

/** Doplní vozu spoj z jízdního řádu (tid, cis/trip, případně linku). */
object TripEnricher {
    private val dpmulMatcher = TripMatchers.byPosition(DPMUL_AGENCY_KEYWORDS)

    /**
     * Vůz je už sloučený ze zdrojů, takže se strategie volí podle něj: vlak podle čísla vlaku, autobus podle
     * přesného čísla spoje (cis + trip z DÚK) a když chybí a vůz zná DPMÚL (jen poloha), hádá se podle polohy.
     */
    private fun match(v: Vehicle, tt: Timetable): TripMatchResult? = when {
        v.train -> TripMatchers.byTrainNumber.match(v, tt)
            ?: if (TrainVariants.baseTrainNo(v.cis) != null) matchCached(v, tt, TripMatchers.byTrainVariant) else null
        else -> TripMatchers.byCisNumber.match(v, tt)
            ?: if (v.source == SourceIds.DPMUL || SourceIds.DPMUL in v.sources) dpmulMatcher.match(v, tt)
            else if (v.source == SourceIds.PID || SourceIds.PID in v.sources) matchCached(v, tt, pidMatcher)
            else null
    }

    // PID: vozy často nemají číslo spoje, které by sedělo na jízdní řád (jiné ČIS / číslování), takže se podle
    // polohy a času hledá spoj stejné linky, jinak by u pražských vozidel nešel najít vůz ke spoji ani trasa.
    // Hledání je drahé a PID jsou tisíce vozů, proto se výsledek na chvíli pamatuje.
    private val pidMatcher = TripMatchers.byPosition()
    private class CachedMatch(val line: String, val result: TripMatchResult?, val atMs: Long)
    private val pidCache = java.util.concurrent.ConcurrentHashMap<String, CachedMatch>()
    private const val PID_CACHE_MS = 90_000L
    private const val PID_CACHE_MAX = 6_000

    /** Nový jízdní řád (jiná id spojů): zapamatovaná přiřazení neplatí. */
    fun clearCache() = pidCache.clear()

    private fun matchCached(v: Vehicle, tt: Timetable, m: TripMatcher): TripMatchResult? {
        val now = System.currentTimeMillis()
        val c = pidCache[v.uid]
        if (c != null && c.line == v.line && now - c.atMs < PID_CACHE_MS) return c.result
        val r = m.match(v, tt)
        if (pidCache.size > PID_CACHE_MAX) pidCache.clear()
        pidCache[v.uid] = CachedMatch(v.line, r, now)
        return r
    }

    /** Linku ze spoje přebírají vozy z DÚK, PID a vlaky; DPMÚL má vlastní (správné) označení linky. */
    private fun adoptsTimetableLine(v: Vehicle) = v.source == SourceIds.DUK || v.source == SourceIds.TRAIN || v.source == SourceIds.PID

    fun enrich(v: Vehicle, tt: Timetable, kindsBatch: LineKinds.Batch? = null): Vehicle {
        val m = match(v, tt)
        if (m == null) {
            // vlak, který teď podle JŘ nejede (souprava stojí po oběhu, DÚK posílá vlastní číslo linky "905"):
            // aspoň skutečná linka podle čísla vlaku (U5, S88) místo "905" / "Os 19024"
            if (v.train && adoptsTimetableLine(v)) tt.trainLine(v.cis)?.let { return v.copy(line = it) }
            return v
        }
        val trip = tt.trips[m.tid] ?: return v
        // druh linky (trolejbus, tramvaj…) ze serveru pro barvy odjezdů a tras z jízdního řádu
        if (v.state != 255 && v.mode.isNotEmpty() && (m.exact || v.line.trim().equals(trip.line.trim(), ignoreCase = true))) {
            if (kindsBatch != null) kindsBatch.add(trip.agency, trip.line, v.mode)
            else LineKinds.learn(trip.agency, trip.line, v.mode)
        }
        var out = v.copy(tid = m.tid, tripMatch = if (m.exact) TripMatch.EXACT else TripMatch.HEURISTIC)
        // PMDP: trip je číslo spoje dopravce, podle něj se stahuje trasa (TransitRepository.pmdpTrip); nepřepisovat
        if (!m.exact && v.source != SourceIds.PMDP) out = out.copy(cis = trip.cis.ifBlank { v.cis }, trip = trip.num.ifBlank { v.trip })
        if (adoptsTimetableLine(v) && trip.line.isNotBlank() && trip.line != "?") out = out.copy(line = trip.line)

        if (v.agency.isBlank() && trip.agency.isNotBlank()) {
            out = out.copy(agency = trip.agency)
        }

        return out
    }
}

// ───────────────────────── geometrie spoje ─────────────────────────

/** Kolik metrů od začátku spoje (po lomené čáře zastávek) vůz je. */
fun interface TripProgress {
    fun along(tid: Int, lat: Double, lng: Double): Double?
}

class TripLocator(private val tt: Timetable) : TripProgress {

    private class Polyline(val lat: DoubleArray, val lng: DoubleArray, val cum: DoubleArray)

    // Trasy spojů pro postup po trase (směr jízdy při párování). Omezená LRU cache: párování podle polohy sahá přes
    // den na tisíce různých spojů a neomezená mapa rostla o desítky MB, které se nikdy neuvolnily.
    private val polylines: MutableMap<Int, Polyline> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<Int, Polyline>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Polyline>?) = size > POLYLINE_CACHE_MAX
        }
    )

    // Přiřazení podle polohy je odhad a bez paměti by se u každého dotazu (a u každého kliknutí na „zobrazit trasu“)
    // mohlo rozhodnout jinak. Spoj, který vozu už byl přiřazen, proto dostává bonus a drží se, dokud vůz
    // opravdu sedí na jiném spoji. Je součástí locatoru, takže s novým jízdním řádem (jiná čísla tid) zaniká.
    private class Sticky(val tid: Int, val line: String, val atMs: Long)
    private val sticky = ConcurrentHashMap<String, Sticky>()

    /** Spoj, který byl tomuto vozu naposledy přiřazen podle polohy (jen pro stejnou linku a ne starý). */
    fun stickyTid(v: Vehicle): Int? {
        val s = sticky[v.uid] ?: return null
        return if (s.line == v.line && System.currentTimeMillis() - s.atMs < STICKY_MS) s.tid else null
    }

    // ───────── postup po trase ─────────

    override fun along(tid: Int, lat: Double, lng: Double): Double? {
        val line = polylines[tid] ?: buildPolyline(tid) ?: return null
        val cosLat = cos(Math.toRadians(lat))
        var bestDist = Double.MAX_VALUE
        var bestPos = 0.0
        for (i in 0 until line.lat.size - 1) {
            val ax = (line.lng[i] - lng) * Geo.M_PER_DEG_LNG * cosLat
            val ay = (line.lat[i] - lat) * Geo.M_PER_DEG_LAT
            val dx = (line.lng[i + 1] - lng) * Geo.M_PER_DEG_LNG * cosLat - ax
            val dy = (line.lat[i + 1] - lat) * Geo.M_PER_DEG_LAT - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(ax + t * dx, ay + t * dy)
            if (d < bestDist) {
                bestDist = d
                bestPos = line.cum[i] + t * (line.cum[i + 1] - line.cum[i])
            }
        }
        return bestPos
    }

    private fun buildPolyline(tid: Int): Polyline? {
        val pts = ArrayList<Stop>()
        for (sid in tt.tripStops(tid)) {
            val s = tt.stop(sid) ?: continue
            if (s.hasCoords) pts.add(s)
        }
        if (pts.size < 2) return null
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) {
            cum[i] = cum[i - 1] + Geo.distanceM(pts[i - 1].lat, pts[i - 1].lng, pts[i].lat, pts[i].lng)
        }
        val line = Polyline(DoubleArray(pts.size) { pts[it].lat }, DoubleArray(pts.size) { pts[it].lng }, cum)
        polylines[tid] = line
        return line
    }

    // ───────── přiřazení podle polohy ─────────

    /**
     * Spoj, který vůz právě jede. Skóre (nižší = lepší): vzdálenost od zastávky + půl vteřiny odchylky
     * od jízdního řádu (po odečtení zpoždění); penalizace za opačný směr, bonus za shodný cíl a číslo spoje.
     */
    fun matchByPosition(v: Vehicle, agencyKeywords: List<String>): Int? {
        val prefer = stickyTid(v)
        val best = matchByPositionUncached(v, agencyKeywords, prefer)
        if (best != null) {
            if (sticky.size > STICKY_MAX) sticky.clear()
            sticky[v.uid] = Sticky(best, v.line, System.currentTimeMillis())
        }
        return best
    }

    private fun matchByPositionUncached(v: Vehicle, agencyKeywords: List<String>, prefer: Int?): Int? {
        val now = nowPrague()
        val wantedHead = foldText(v.destination)
        val maxDist = maxStopDistance(v)
        var best: Int? = null
        var bestScore = SCORE_LIMIT
        for (daysBack in 0L..1L) {
            val day = now.toLocalDate().minusDays(daysBack)
            val rel = secondsSinceMidnight(day, now) - v.delay * 60.0
            val active = tt.activeSvcs(day)
            val trips = tt.trips
            for (tid in tt.tripsOfLine(v.line, agencyKeywords)) {
                // filtr přes sloupce: DbTrip (nový objekt) až pro spoje, které v tu dobu jedou; linka má tisíce
                // spojů a párují se stovky vozů => jinak stovky MB odpadu a GC zasekávající UI
                if (!trips.has(tid) || trips.svc[tid] !in active || rel < trips.t0[tid] - 900 || rel > trips.t1[tid] + 900) continue
                val trip = trips[tid] ?: continue
                val score = scoreTrip(v, tid, trip, rel, wantedHead, maxDist, tid == prefer) ?: continue
                if (score < bestScore) { best = tid; bestScore = score }
            }
        }
        return best
    }

    private fun scoreTrip(v: Vehicle, tid: Int, trip: DbTrip, rel: Double, wantedHead: String, maxDist: Double, preferred: Boolean): Double? {
        val times = tt.tripTimes(tid) ?: return null
        // Vzdálenost k ÚSEKU mezi dvěma po sobě jdoucími zastávkami a čas interpolovaný po něm (ne jen k zastávkám):
        // vůz uprostřed dlouhého úseku (AE Dejvická → Letiště, příměstské linky) je od zastávek daleko, ale na trase.
        var score = Double.MAX_VALUE
        var legHeading = Double.NaN   // NaN = žádný úsek (bez zabaleného Double?)
        val k = cos(Math.toRadians(v.lat)) * Geo.M_PER_DEG_LNG
        val px = v.lng * k
        val py = v.lat * Geo.M_PER_DEG_LAT
        var prev = -1
        for (j in times.stops.indices) {
            val b = tt.stop(times.stops[j]) ?: continue
            if (!b.hasCoords) continue
            val i = prev
            prev = j
            if (i < 0) continue
            val a = tt.stop(times.stops[i])!!
            val ax = a.lng * k; val ay = a.lat * Geo.M_PER_DEG_LAT
            val dx = b.lng * k - ax; val dy = b.lat * Geo.M_PER_DEG_LAT - ay
            val len2 = dx * dx + dy * dy
            val f = if (len2 < 1e-9) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(px - ax - dx * f, py - ay - dy * f)
            if (d > maxDist) continue
            val t = times.dep[i] + (times.arr[j] - times.dep[i]) * f
            val c = d + 0.5 * abs(t - rel)
            if (c < score) { score = c; legHeading = Geo.bearingDeg(a.lat, a.lng, b.lat, b.lng) }
        }
        if (score == Double.MAX_VALUE) return null

        // Směr jízdy: nejdřív podle postupu po trase spoje (z historie pohybu). Ten nezávisí na zatáčkách, kdežto
        // úhel úsečky mezi zastávkami se od skutečného směru v oblouku liší klidně o 90° i víc. Protisměrný spoj
        // má postup opačný. Azimut se použije jen když historie pohybu chybí a je jen penalizací (dřív tvrdé
        // zamítnutí vyřazovalo správný spoj, a zbyl jen ten opačný nebo žádný).
        var dirKnown = false
        val trail = v.trail
        if (trail != null && Geo.distanceM(trail.first, trail.second, v.lat, v.lng) >= MIN_TRAIL_M) {
            val a0 = along(tid, trail.first, trail.second)
            val a1 = along(tid, v.lat, v.lng)
            if (a0 != null && a1 != null) {
                val moved = a1 - a0
                if (moved < -PROGRESS_EPS_M) { score += WRONG_DIRECTION_PENALTY; dirKnown = true }
                else if (moved > PROGRESS_EPS_M) { score -= RIGHT_DIRECTION_BONUS; dirKnown = true }
            }
        }
        if (!dirKnown) {
            val vehicleHeading = v.heading?.takeIf { it != 0.0 }
            if (vehicleHeading != null && !legHeading.isNaN() && Geo.angleDiff(vehicleHeading, legHeading) > 90) {
                score += HEADING_MISMATCH_PENALTY
            }
        }
        if (preferred) score -= STICKY_BONUS
        val tripHead = tt.foldedHead(trip.head)
        if (wantedHead.isNotBlank() && tripHead.isNotBlank()) {
            if (wantedHead in tripHead || tripHead in wantedHead) {
                score -= 250
            } else {
                return null
            }
        }
        if (v.finalStation != 0 && times.stops.isNotEmpty()) {
            if (v.finalStation == times.stops.last()) {
                score -= 300
            } else if (v.finalStation == times.stops.first()) {
                return null
            }
        }
        if (v.trip.isNotBlank() && trip.num == v.trip) score -= 1000
        return score
    }

    /** Záloha pro vozy bez použitelného cis: dnešní spoj stejné linky vedoucí nejblíž vozu. */
    fun nearestOnLine(line: String, lat: Double, lng: Double, maxDist: Double = DEFAULT_STOP_DIST_M): Int? {
        val now = nowPrague()
        val today = now.toLocalDate()
        val rel = secondsSinceMidnight(today, now)
        val active = tt.activeSvcs(today)
        var best: Int? = null
        var bestDist = Double.MAX_VALUE
        val trips = tt.trips
        for (tid in 0..trips.maxId) {
            if (trips.line[tid] != line || trips.svc[tid] !in active) continue
            if (rel < trips.t0[tid] - 600 || rel > trips.t1[tid] + 600) continue
            for (sid in tt.tripStops(tid)) {
                val s = tt.stop(sid) ?: continue
                if (!s.hasCoords) continue
                val d = Geo.distanceM(lat, lng, s.lat, s.lng)
                if (d < bestDist) { bestDist = d; best = tid }
            }
        }
        return if (bestDist <= maxDist) best else null
    }

    private companion object {
        const val SCORE_LIMIT = 800.0
        const val DEFAULT_STOP_DIST_M = 700.0
        const val MIN_TRAIL_M = 15.0
        const val PROGRESS_EPS_M = 5.0
        const val WRONG_DIRECTION_PENALTY = 500.0
        const val RIGHT_DIRECTION_BONUS = 60.0
        const val HEADING_MISMATCH_PENALTY = 300.0
        const val STICKY_BONUS = 150.0
        const val STICKY_MS = 10 * 60_000L
        const val STICKY_MAX = 6_000
        const val POLYLINE_CACHE_MAX = 2_000   // ~1 kB na spoj
    }
}
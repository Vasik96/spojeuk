package com.vasik96.spojeuk

// Stání vozu v točně (na výchozí / konečné zastávce). Sdílí detail vozu (karta s odpočtem) i mapa (žlutý štítek).

/**
 * Stojí vůz v točně? Podle jízdního řádu (spoj ještě nezačal / už skončil) a vzdálenosti od výchozí / konečné
 * zastávky. Na výchozí zastávce se nevěří zápornému zpoždění (vůz ze zastávky dřív neodjede) a kladné se k odjezdu
 * přičte (přijel pozdě z minulého spoje). Časy jsou sekundy od půlnoci dne spoje; [dayShift] = spoj ze včerejška.
 */
internal fun detectLayover(
    v: Vehicle,
    firstDep: Int, firstLat: Double, firstLng: Double, firstName: String?,
    lastArr: Int, lastLat: Double, lastLng: Double, lastName: String?,
    dayShift: Boolean,
    radiusM: Double = LAYOVER_RADIUS_M,
): Layover? {
    if (firstDep < 0 || v.ageSec() > 180) return null
    val nowDt = nowPrague()
    val nowSec = nowDt.toLocalTime().toSecondOfDay() + if (dayShift) 86400 else 0
    val lateSec = v.delay.coerceAtLeast(0) * 60
    val departSec = firstDep + lateSec
    fun near(lat: Double, lng: Double) =
        (lat != 0.0 || lng != 0.0) && Geo.distanceM(v.lat, v.lng, lat, lng) <= radiusM
    // ještě nevyjel (+ krátká rezerva: zdroj odjezd hlásí s pár desítkami sekund zpoždění)
    if (nowSec < departSec + LAYOVER_DEPART_GRACE_S) {
        val baseDay = nowDt.toLocalDate().minusDays(if (dayShift) 1 else 0)
        val departAtMs = baseDay.atStartOfDay(PRAGUE_ZONE).toInstant().toEpochMilli() + departSec * 1000L
        return when {
            near(firstLat, firstLng) -> Layover(Layover.Kind.AT_START, firstName, departAtMs)
            // daleko před odjezdem a mimo zastávku: spíš špatně přiřazený spoj než přejezd, nic netvrdit
            departSec - nowSec <= LAYOVER_MAX_LEAD_S -> Layover(Layover.Kind.BEFORE_START, firstName, departAtMs)
            else -> null
        }
    }
    val plannedNow = nowSec - v.delay * 60
    if (lastArr >= 0 && plannedNow >= lastArr && near(lastLat, lastLng)) {
        return Layover(Layover.Kind.AT_END, lastName, null)
    }
    return null
}

/**
 * Stání v točně podle spoje [tid] z jízdního řádu ([times] = jeho časy, když už je volající má). Levné (časy spoje jsou
 * v cache), volá se i pro všechny vozy na mapě po každé dávce poloh.
 */
internal fun timetableLayover(
    v: Vehicle, tt: Timetable, tid: Int, times: TripTimes? = null, finalName: String? = null,
    radiusM: Double = LAYOVER_RADIUS_M,
): Layover? {
    val trip = tt.trips[tid] ?: return null
    val tm = times ?: tt.tripTimes(tid) ?: return null
    if (tm.stops.isEmpty()) return null
    var rel = nowPrague().toLocalTime().toSecondOfDay() - v.delay * 60
    if (rel < trip.t0 - 3600 && rel + 86400 <= trip.t1 + 3600) rel += 86400
    val s0 = tt.stops[tm.stops.first()]
    val sN = tt.stops[tm.stops.last()]
    return detectLayover(
        v,
        firstDep = tm.dep.firstOrNull() ?: -1, firstLat = s0?.lat ?: 0.0, firstLng = s0?.lng ?: 0.0,
        firstName = s0?.name?.let { prettyName(it) },
        lastArr = tm.arr.lastOrNull() ?: -1, lastLat = sN?.lat ?: 0.0, lastLng = sN?.lng ?: 0.0,
        lastName = finalName ?: sN?.name?.let { prettyName(it) },
        dayShift = rel >= 86400,
        radiusM = radiusM,
    )
}

/** Jak daleko od výchozí / konečné zastávky ještě vůz "stojí v točně" (točny a nádraží bývají rozlehlé). */
internal const val LAYOVER_RADIUS_M = 300.0

/**
 * Žlutý obrys štítku na mapě jen u vozu přímo na výchozí / konečné zastávce: širší [LAYOVER_RADIUS_M] (karta v detailu)
 * by označil i vůz, který k zastávce teprve přijíždí nebo z ní už odjel.
 */
internal const val TERMINUS_MARK_RADIUS_M = 150.0

/**
 * Fronta v točně: vůz, který podle jízdního řádu stojí na výchozí / konečné (do [LAYOVER_RADIUS_M]), ale je od zastávky
 * dál než [TERMINUS_MARK_RADIUS_M], je žlutý, když stojí do této vzdálenosti od jiného žlutého vozu (i řetězem).
 */
internal const val TERMINUS_QUEUE_GAP_M = 60.0

/** Po plánovaném odjezdu se ještě chvíli ukazuje "odjíždí", než zdroj pohyb nahlásí. */
internal const val LAYOVER_DEPART_GRACE_S = 60

/** Nejvýš jak dlouho před odjezdem se ukáže "spoj ještě nevyjel", když vůz na výchozí zastávce není. */
internal const val LAYOVER_MAX_LEAD_S = 30 * 60


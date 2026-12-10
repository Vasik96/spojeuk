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
    // odjezd už měl být, ale vůz pořád stojí na výchozí (zdroj zpoždění před odjezdem nehlásí); vůz, který už jede
    // po trase, z toho vyřadí departedAlong
    if (nowSec < departSec + LAYOVER_LATE_START_S && near(firstLat, firstLng)) {
        val baseDay = nowDt.toLocalDate().minusDays(if (dayShift) 1 else 0)
        val departAtMs = baseDay.atStartOfDay(PRAGUE_ZONE).toInstant().toEpochMilli() + departSec * 1000L
        return Layover(Layover.Kind.AT_START, firstName, departAtMs)
    }
    val plannedNow = nowSec - v.delay * 60
    // na konečnou dojel i o chvíli dřív, než říká jízdní řád se zpožděním (zdroj zpoždění zaokrouhluje); u okružních
    // spojů (výchozí = konečná) až v druhé polovině jízdy, ne hned po odjezdu
    val endFrom = maxOf(lastArr - LAYOVER_END_EARLY_S, (firstDep + lastArr) / 2)
    if (lastArr >= 0 && plannedNow >= endFrom && near(lastLat, lastLng)) {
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
    val l = detectLayover(
        v,
        firstDep = tm.dep.firstOrNull() ?: -1, firstLat = s0?.lat ?: 0.0, firstLng = s0?.lng ?: 0.0,
        firstName = s0?.name?.let { prettyName(it) },
        lastArr = tm.arr.lastOrNull() ?: -1, lastLat = sN?.lat ?: 0.0, lastLng = sN?.lng ?: 0.0,
        lastName = finalName ?: sN?.name?.let { prettyName(it) },
        dayShift = rel >= 86400,
        radiusM = radiusM,
    ) ?: return null
    if (l.kind == Layover.Kind.AT_END) return l
    // jízdní řád říká „ještě nevyjel“, ale vůz už jede po trase spoje: vyjel (dřív, nebo zdroj hlásí špatné zpoždění)
    val pts = tm.stops.asSequence().take(DEPART_CHECK_STOPS)
        .mapNotNull { tt.stops[it]?.takeIf { s -> s.lat != 0.0 || s.lng != 0.0 }?.let { s -> s.lat to s.lng } }.toList()
    return if (departedAlong(v, pts)) null else l
}

/**
 * Vůz už vyjel z výchozí zastávky: je na trase spoje (lomená čára prvních zastávek [pts]) aspoň [DEPART_MIN_PROGRESS_M]
 * za výchozí, nedávno se pohnul a jeho předchozí poloha ([Vehicle.trail]) je na trase za ním (jede po ní dopředu).
 * Vůz stojící v točně (i za výchozí zastávkou na trase) se nepohybuje, takže se za vyjetý nebere.
 */
internal fun departedAlong(v: Vehicle, pts: List<Pair<Double, Double>>, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (pts.size < 2) return false
    val trail = v.trail ?: return false
    if (v.movedAtMs == 0L || nowMs - v.movedAtMs > DEPART_MOVED_RECENT_MS) return false
    val here = progressAlong(pts, v.lat, v.lng)
    if (here.second > DEPART_ROUTE_OFF_M || here.first < DEPART_MIN_PROGRESS_M) return false
    val back = progressAlong(pts, trail.first, trail.second)
    return back.second <= DEPART_ROUTE_OFF_M && back.first < here.first - DEPART_FORWARD_M
}

/** Poloha podél lomené čáry: (vzdálenost od začátku, kolmá odchylka) v metrech. */
private fun progressAlong(pts: List<Pair<Double, Double>>, lat: Double, lng: Double): Pair<Double, Double> {
    val cosLat = kotlin.math.cos(Math.toRadians(lat))
    var cum = 0.0
    var bestD = Double.MAX_VALUE
    var bestPos = 0.0
    for (i in 0 until pts.size - 1) {
        val ax = (pts[i].second - lng) * Geo.M_PER_DEG_LNG * cosLat
        val ay = (pts[i].first - lat) * Geo.M_PER_DEG_LAT
        val dx = (pts[i + 1].second - lng) * Geo.M_PER_DEG_LNG * cosLat - ax
        val dy = (pts[i + 1].first - lat) * Geo.M_PER_DEG_LAT - ay
        val len2 = dx * dx + dy * dy
        val len = kotlin.math.sqrt(len2)
        val t = if (len2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
        val d = kotlin.math.hypot(ax + t * dx, ay + t * dy)
        if (d < bestD) { bestD = d; bestPos = cum + t * len }
        cum += len
    }
    return bestPos to bestD
}

/** Kolik prvních zastávek spoje stačí na kontrolu odjezdu (dál by se trasa mohla vracet kolem točny). */
private const val DEPART_CHECK_STOPS = 6
/** Odchylka od lomené čáry zastávek, která se ještě bere jako „na trase“ (čára mezi zastávkami zatáčky zkracuje). */
private const val DEPART_ROUTE_OFF_M = 80.0
/** Jak daleko za výchozí zastávkou po trase vůz musí být. */
private const val DEPART_MIN_PROGRESS_M = 40.0
/** O kolik metrů dopředu po trase se vůz musel posunout. */
private const val DEPART_FORWARD_M = 10.0
/** Pohyb musí být čerstvý (vůz, který dojel na místo a stojí, nevyjíždí). */
private const val DEPART_MOVED_RECENT_MS = 90_000L

/** Jak daleko od výchozí / konečné zastávky ještě vůz "stojí v točně" (točny a nádraží bývají rozlehlé). */
internal const val LAYOVER_RADIUS_M = 230.0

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

/** Vůz, který se tak dlouho nepohnul, stojí: u žlutého vozu je žlutý, i když ho jízdní řád v točně nemá. */
internal const val TERMINUS_STILL_MS = 60_000L

/** Po plánovaném odjezdu se ještě chvíli ukazuje "odjíždí", než zdroj pohyb nahlásí. */
internal const val LAYOVER_DEPART_GRACE_S = 60

/** Jak dlouho po plánovaném odjezdu vůz stojící na výchozí zastávce ještě „čeká na odjezd“. */
internal const val LAYOVER_LATE_START_S = 5 * 60

/** O kolik dřív než podle jízdního řádu (se zpožděním) se vůz u konečné už bere jako dojetý. */
internal const val LAYOVER_END_EARLY_S = 3 * 60

/** Nejvýš jak dlouho před odjezdem se ukáže "spoj ještě nevyjel", když vůz na výchozí zastávce není. */
internal const val LAYOVER_MAX_LEAD_S = 30 * 60


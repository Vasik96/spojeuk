package com.vasik96.spojeuk

import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ViewBox(val s: Double, val w: Double, val n: Double, val e: Double) {
    fun contains(lat: Double, lng: Double) = lat in s..n && lng in w..e

    fun expanded(f: Double): ViewBox {
        val dy = (n - s) * f
        val dx = (e - w) * f
        return ViewBox(s - dy, w - dx, n + dy, e + dx)
    }
}

/**
 * Jedno místo, které drží pohyb všech vozidel. Místo N coroutin / N MarkerState animací
 * běží jedna smyčka (v MapScreen, synchronizovaná s vykreslením každého snímku), která volá [tick]
 * a výsledek rozdá mapě.
 */
internal class MotionHub(
    private val routes: VehicleRoutes?,
    private val scope: CoroutineScope,   // main scope z rememberCoroutineScope()
    /** SystemClock.elapsedRealtime; parametr kvůli testům. */
    private val elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    inner class Entry(var vehicle: Vehicle) {
        val motion = VehicleMotion(vehicle.lat, vehicle.lng, vehicle.observedAtMs, isTrain = vehicle.train, elapsed = elapsed)
        var pos = LatLng(vehicle.lat, vehicle.lng)
        var wantKey: String? = null      // jakou trasu vůz chce (null = pohyb po přímce)
        var routeKey: String? = null     // pro jakou trasu už běží / doběhlo načítání
        var lastTick = 0L
        /** Rychlost vykreslené polohy (stupně za ms) z posledního ticku: overlay z ní dopočítá polohu v každém snímku. */
        var velLat = 0.0
        var velLng = 0.0
        var routeJob: Job? = null

        // posun kreslené polohy (vlaky stálý v místě přes sebe, viz [TrainSlots]); model pohybu o něm neví
        private var offLat = 0.0
        private var offLng = 0.0
        private var fromLat = 0.0
        private var fromLng = 0.0
        private var toLat = 0.0
        private var toLng = 0.0
        private var offStart = 0L

        /** Vůz se na mapě právě objevuje: rovnou na svém místě. */
        fun placeAt(lat: Double, lng: Double) {
            offLat = lat; fromLat = lat; toLat = lat
            offLng = lng; fromLng = lng; toLng = lng
            pos = LatLng(vehicle.lat + lat, vehicle.lng + lng)
        }

        /** Vůz už na mapě je: na nové místo dojede plynule. */
        fun moveTo(lat: Double, lng: Double, now: Long) {
            if (lat == toLat && lng == toLng) return
            fromLat = offLat; fromLng = offLng
            toLat = lat; toLng = lng
            offStart = now
        }

        fun shiftedPosition(now: Long): LatLng {
            val p = motion.positionAt(now)
            if (offLat != toLat || offLng != toLng) {
                val f = ((now - offStart) / SLOT_MOVE_MS.toDouble()).coerceIn(0.0, 1.0)
                offLat = if (f >= 1.0) toLat else fromLat + (toLat - fromLat) * f
                offLng = if (f >= 1.0) toLng else fromLng + (toLng - fromLng) * f
            }
            return if (offLat == 0.0 && offLng == 0.0) p else LatLng(p.latitude + offLat, p.longitude + offLng)
        }
    }

    private val entries = HashMap<String, Entry>()

    /**
     * Vozy, které chtějí trasu, kterou ještě nemají (wantKey != routeKey). [ensureRoutes] běží každých 33 ms a dřív
     * kvůli tomu procházel všech ~2 300 vozidel (porovnání řetězců); teď jen tyhle.
     */
    private val needRoute = LinkedHashSet<Entry>()

    private fun markRouteNeed(e: Entry) {
        if (e.wantKey != null && e.wantKey != e.routeKey) needRoute.add(e) else needRoute.remove(e)
    }

    /** Kdy přišla poslední dávka vozidel (0 = ještě žádná). */
    private var lastUpdateAt = 0L

    /** Kolik z doby od poslední dávky byla appka na pozadí (snímky i polling stály). */
    private var pausedSinceUpdate = 0L

    /** Od kdy je appka na pozadí (0 = je vidět). */
    private var pausedAt = 0L

    /** Poslední viditelná oblast z [tick] (s okrajem): vůz v ní se po delší pauze nepřenáší skokem. */
    private var lastView: ViewBox? = null

    /**
     * Mapa je vidět (záložka otevřená). Zavřená mapa nekreslí snímky, takže animace by čekaly na první snímek a po
     * návratu na mapu by se přehrály všechny naráz ze zastaralých poloh; vozy se tam proto přesouvají rovnou
     * (po otevření mapy se stejně znovu objevují).
     */
    var active = true
        set(value) {
            field = value
            if (!value) hiddenSinceUpdate = true
        }

    /** Mapa byla od poslední dávky zavřená (jiná záložka). */
    private var hiddenSinceUpdate = false

    /**
     * Vozy, které na chvíli vypadly z dat (jedna dvě odpovědi bez nich: stáří polohy, výpadek zdroje). Když se do
     * [GRACE_MS] vrátí, naváže se na jejich dosavadní pohyb; jinak by se objevily jinde bez animace (skok).
     */
    private val gone = HashMap<String, Pair<Entry, Long>>()

    /** Vozy oživené z [gone] v právě zpracovávané dávce: na mapě mezitím zmizely, objeví se rovnou na skutečném místě. */
    private val revivedNow = HashSet<Entry>()

    private fun obtain(k: String, v: Vehicle, now: Long): Entry {
        entries[k]?.let { return it }
        val revived = gone.remove(k)?.first
            ?.takeIf { haversineMeters(it.pos, LatLng(v.lat, v.lng)) <= REVIVE_MAX_M }
        val e = revived ?: Entry(v)
        if (revived != null) revivedNow += revived
        entries[k] = e
        return e
    }

    /** Appka odešla na pozadí: čas pohybu se zastaví (viz [onStart]). */
    fun onStop() {
        if (pausedAt == 0L) pausedAt = elapsed().coerceAtLeast(1L)
    }

    /**
     * Návrat z pozadí: pohyb pokračuje tam, kde se zastavil. Rozjetá animace by jinak byla podle hodin dávno v cíli
     * a první snímek po návratu by vůz ukázal o kus dál než snímek obrazovky před odchodem (skok).
     */
    fun onStart() {
        val at = pausedAt
        if (at == 0L) return
        pausedAt = 0L
        val now = elapsed()
        val d = now - at
        if (d <= 0) return
        for (e in entries.values) { e.motion.shiftClock(d, now); if (e.lastTick > 0) e.lastTick = minOf(e.lastTick + d, now) }
        for ((e, _) in gone.values) { e.motion.shiftClock(d, now); if (e.lastTick > 0) e.lastTick = minOf(e.lastTick + d, now) }
        if (lastUpdateAt > 0) pausedSinceUpdate += d
    }

    fun positionOf(k: String): LatLng? = entries[k]?.pos

    fun entryOf(k: String): Entry? = entries[k]

    /**
     * Voláno při každé nové dávce vozidel. Každý nový fix se VŽDY odanimuje z aktuální pozice do nové (A -> B).
     * [followRoads] jen určuje, jestli se mezi A a B jede po trase spoje (silnici), nebo po přímce.
     */
    fun update(
        list: List<Pair<String, Vehicle>>,
        followRoads: Boolean,
        offsets: Map<String, Pair<Double, Double>> = emptyMap(),
    ) {
        val alive = HashSet<String>(list.size * 2)
        val now = elapsed()
        // Mapa (záložka) byla zavřená a polohy se dlouho neobnovovaly: zobrazené polohy jsou zastaralé a vozy se stejně
        // znovu objevují => skočit. Na otevřené mapě (pomalý zdroj, výpadek) se animuje dál.
        val gap = if (lastUpdateAt > 0) now - lastUpdateAt else 0L
        val snapAll = lastUpdateAt > 0 && hiddenSinceUpdate && gap - pausedSinceUpdate > STALE_BATCH_MS
        hiddenSinceUpdate = !active
        // Dlouho žádná dávka jen kvůli pozadí (minimalizace, zamčený telefon): mapa je pořád ta samá a vůz, na který
        // se uživatel díval, má k nové poloze dojet animací. Skočí jen vozy mimo záběr a ty, které ujely moc daleko
        // (animace přes půl města by nebyla jízda).
        val longAway = lastUpdateAt > 0 && gap > STALE_BATCH_MS
        val view = lastView
        val prevUpdateAt = lastUpdateAt
        val prevPaused = pausedSinceUpdate
        lastUpdateAt = now
        pausedSinceUpdate = 0L
        revivedNow.clear()
        var anyNew = false
        for ((k, v) in list) {
            alive += k
            val fresh = k !in entries
            val e = obtain(k, v, now)
            e.vehicle = v
            val off = offsets[k]
            if (fresh) e.placeAt(off?.first ?: 0.0, off?.second ?: 0.0)
            else e.moveTo(off?.first ?: 0.0, off?.second ?: 0.0, now)
            // azimut z DPMÚL je směr k nejbližší zastávce vzdušnou čarou, ne směr jízdy: tam směr určí realtime pohyb
            val heading = if (v.source == SourceIds.DPMUL) null else v.heading?.takeIf { it != 0.0 }
            // Oživený vůz na mapě mezitím zmizel a teď se znovu objevuje (prolnutí): objevit ho rovnou na skutečném
            // místě, ne tam, kde zmizel, a pak ho 1 s táhnout přes mapu (zmizení a „zaškobrtnutí“ zpět).
            val snap = snapAll || !active || e in revivedNow || (longAway && (
                (view != null && !view.contains(e.pos.latitude, e.pos.longitude)) ||
                    haversineMeters(e.pos, LatLng(v.lat, v.lng)) > STALE_ANIMATE_MAX_M))
            if (e.motion.onFix(v.lat, v.lng, v.observedAtMs, heading = heading, predict = followRoads, snap = snap)) anyNew = true

            // trasa je potřeba i bez "sledovat silnice", když zdroj nedává spolehlivý azimut (DPMÚL): šipka směru se
            // bere z ní (pohyb vozu pak dál jde po přímce, trasu používá jen predikce)
            e.wantKey = if (followRoads || heading == null) "${v.tid}|${v.cis}|${v.trip}" else null
            if (e.wantKey == null && e.routeKey != null) {
                e.routeKey = null
                e.routeJob?.cancel()
                e.motion.setRoute(null)
            }
            markRouteNeed(e)
        }
        // Dávka po pozadí bez jediné nové polohy (přepočet staré odpovědi po selhání dotazu) nic nepřinesla: dlouhá
        // pauza platí dál až pro dávku, která polohy opravdu posune (jinak by vozy, které ujely moc daleko, dojížděly
        // animací). Jen po pozadí: na otevřené mapě jsou stejné polohy (stojící vůz, držená poloha) běžná dávka.
        if (!anyNew && prevPaused > 0) { lastUpdateAt = prevUpdateAt; pausedSinceUpdate = prevPaused }
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val (k, e) = iter.next()
            if (k !in alive) {
                // trasa i pohyb se pamatují (načítání trasy dobíhá), vůz se může za chvíli vrátit
                gone[k] = e to now
                iter.remove()
                needRoute.remove(e)
            }
        }
        val g = gone.iterator()
        while (g.hasNext()) {
            val (_, pair) = g.next()
            if (now - pair.second > GRACE_MS) { pair.first.routeJob?.cancel(); g.remove() }
        }
    }

    /**
     * Načte trasy (OSRM / tvary) jen vozidlům ve viditelné oblasti a nejvýš [MAX_LAUNCH] za volání.
     * Dřív se trasa hledala pro všechna vozidla najednou (u PID tisíce), což zatěžovalo CPU i síť.
     * Při oddálení ([enabled] = false) se nic nespouští, vozidla se pohybují po přímce.
     */
    fun ensureRoutes(view: ViewBox?, enabled: Boolean) {
        if (!enabled) return
        var launched = 0
        val it = needRoute.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val want = e.wantKey
            if (want == null || e.routeKey == want) { it.remove(); continue }
            if (view != null && !view.contains(e.pos.latitude, e.pos.longitude)) continue
            val routes = routes ?: continue
            e.routeKey = want
            it.remove()
            e.routeJob?.cancel()
            e.routeJob = scope.launch {
                repeat(4) {
                    val r = routes.get(e.vehicle)
                    if (r != null) {
                        e.motion.setRoute(r)
                        return@launch
                    }
                    delay(20_000)
                }
            }
            if (++launched >= MAX_LAUNCH) break
        }
    }

    /**
     * Přepočítá pozice (levné). Vozidla mimo [view] se posouvají jen zhruba jednou za vteřinu,
     * aby po najetí do pohledu nebyla daleko od skutečné polohy. Vrací true, když se aspoň jedna změnila.
     */
    fun tick(now: Long, view: ViewBox? = null, offscreen: Boolean = true): Boolean {
        // Na pozadí se nehýbe nic: snímky tam nejsou vidět a animace dávky zpracované na pozadí by doběhla neviditelně,
        // po návratu by vůz byl rovnou o kus dál než na snímku obrazovky z odchodu (skok). Počká na první snímek po návratu.
        if (pausedAt != 0L) return false
        if (view != null) lastView = view
        var changed = false
        for (e in entries.values) {
            if (view != null && !view.contains(e.pos.latitude, e.pos.longitude)) {
                // [offscreen] = false: jen vozy v záběru (levný krok při otevírání panelu vozu)
                if (!offscreen || now - e.lastTick < OFFSCREEN_TICK_MS) continue
            }
            val dt = now - e.lastTick
            e.lastTick = now
            val p = e.shiftedPosition(now)
            // skok (snap / teleport) není jízda: s rychlostí skok/33 ms by overlay vůz pár snímků kreslil daleko za cílem
            val jumped = e.motion.takeJump()
            if (p != e.pos) {
                if (dt in 1..1_500 && !jumped) {
                    e.velLat = (p.latitude - e.pos.latitude) / dt
                    e.velLng = (p.longitude - e.pos.longitude) / dt
                } else { e.velLat = 0.0; e.velLng = 0.0 }
                e.pos = p
                changed = true
            } else { e.velLat = 0.0; e.velLng = 0.0 }
        }
        return changed
    }

    /** Posune jediné vozidlo (zvýrazněné, které se kreslí zvlášť a hýbe se plynule). */
    fun tickKey(k: String, now: Long) {
        if (pausedAt != 0L) return
        val e = entries[k] ?: return
        val dt = now - e.lastTick
        e.lastTick = now
        val p = e.shiftedPosition(now)
        if (e.motion.takeJump()) { e.velLat = 0.0; e.velLng = 0.0 }
        else if (dt in 1..1_500) {
            e.velLat = (p.latitude - e.pos.latitude) / dt
            e.velLng = (p.longitude - e.pos.longitude) / dt
        }
        e.pos = p
    }

    fun clear() {
        entries.values.forEach { it.routeJob?.cancel() }
        entries.clear()
        needRoute.clear()
        gone.values.forEach { it.first.routeJob?.cancel() }
        gone.clear()
    }

    private companion object {
        const val MAX_LAUNCH = 12
        /** Za jak dlouho vlak dojede na nové místo v řadě. */
        const val SLOT_MOVE_MS = 1_000L
        /** Mezera mezi dávkami vozidel, po které se zobrazené polohy berou jako zastaralé (běžně chodí po ~6 s). */
        const val STALE_BATCH_MS = 45_000L
        /** Po delší pauze (pozadí) se do nové polohy animuje jen vůz, který se posunul nejvýš o tolik; dál skočí. */
        const val STALE_ANIMATE_MAX_M = TELEPORT_M
        const val OFFSCREEN_TICK_MS = 1000L
        const val GRACE_MS = 90_000L
        /** Dál se vůz za [GRACE_MS] reálně nedostane; větší skok = jiný vůz pod stejným klíčem, nenavazovat. */
        const val REVIVE_MAX_M = 2_500.0
    }
}

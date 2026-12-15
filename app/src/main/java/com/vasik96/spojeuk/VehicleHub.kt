package com.vasik96.spojeuk

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/** Výsledek jednoho kola: vozy, stav zdrojů a hotový text pro UI. */
data class Fleet(
    val vehicles: List<Vehicle>,
    val reports: List<SourceReport>,
    /** "DPMÚL, DÚK", "DÚK (MHD zastaralé)", … */
    val label: String,
    /** Kolik poloh je jen "držených" z minula a nikdo jiný je nepokrývá čerstvě. */
    val warningCount: Int,
) {
    private val byTid: Map<Int, List<Vehicle>> by lazy { vehicles.filter { it.tid != 0 }.groupBy { it.tid } }

    /** Vůz, který právě jede spoj [leg] (přednost má přesné přiřazení a čerstvé polohy). */
    fun liveOn(leg: Leg, day: LocalDate, nowMs: Long = System.currentTimeMillis()): Vehicle? {
        val now = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), PRAGUE_ZONE)
        val rel = secondsSinceMidnight(day, now)
        if (rel < leg.t0 - 3600 || rel > leg.t1 + 3600) return null
        val candidates = byTid[leg.tid]?.filter { it.state != 255 && it.delay > -30 && it.ageSec(nowMs) <= (if (it.train) 900 else 600) } ?: return null
        return candidates.firstOrNull { it.tripMatch == TripMatch.EXACT }
            ?: candidates.firstOrNull { it.tripMatch == TripMatch.HEURISTIC }
    }

    companion object {
        val EMPTY = Fleet(emptyList(), emptyList(), "", 0)
    }
}

data class VehicleSourceOption(
    val id: String,
    val name: String,
    val desc: String = "",
)

/**
 * Směr jízdy z posunu polohy, pro vozy, které azimut nedávají (nebo dávají 0).
 *
 * Drží krátkou historii poloh každého vozu. Směr se počítá z nejnovějšího bodu historie vzdáleného aspoň
 * [minMoveM] od aktuální polohy (tedy lokálně, ne z hrubé tětivy přes zatáčku) a ten bod se vozu přikládá
 * jako [Vehicle.trail] pro určení směru po trase spoje.
 *
 * Azimut DPMÚL je směr k nejbližší zastávce, ne směr jízdy, proto se u DPMÚL nikdy nepoužije.
 */
class HeadingTracker(private val minMoveM: Double = 20.0) {
    private class State {
        val pts = ArrayList<Pair<Double, Double>>()
        var heading: Double? = null
        var trail: Pair<Double, Double>? = null
        var seenMs = 0L
        var movedMs = 0L
    }

    private val states = HashMap<String, State>()
    private var prunedAt = 0L

    @Synchronized
    fun track(v: Vehicle, nowMs: Long = System.currentTimeMillis()): Vehicle {
        // úklid nejvýš jednou za minutu: dřív běžel při KAŽDÉM volání, jakmile bylo vozů víc než MAX_STATES
        // (s Prahou ~3600) => při každé obnově 3600 × 3600 průchodů mapou, na hlavním vlákně zásek ~150 ms
        if (states.size > MAX_STATES && nowMs - prunedAt > PRUNE_EVERY_MS) {
            prunedAt = nowMs
            states.entries.removeAll { nowMs - it.value.seenMs > STATE_TTL_MS }
        }
        val st = states.getOrPut(v.uid) { State() }
        st.seenMs = nowMs
        val here = v.lat to v.lng

        val last = st.pts.lastOrNull()
        if (last != null && Geo.distanceM(last.first, last.second, v.lat, v.lng) > JUMP_M) {
            // skok (jiný vůz pod stejným klíčem, výpadek GPS): stará stopa neplatí
            st.pts.clear(); st.heading = null; st.trail = null
        }
        val tail = st.pts.lastOrNull()
        if (tail == null || Geo.distanceM(tail.first, tail.second, v.lat, v.lng) >= STEP_M) {
            if (tail != null) st.movedMs = nowMs
            st.pts.add(here)
            if (st.pts.size > MAX_POINTS) st.pts.removeAt(0)
        }

        val anchor = st.pts.lastOrNull { Geo.distanceM(it.first, it.second, v.lat, v.lng) >= minMoveM }
        if (anchor != null) {
            // přesně 0° by zbytek appky bral jako „azimut neznámý“
            st.heading = Geo.bearingDeg(anchor.first, anchor.second, v.lat, v.lng).let { if (it == 0.0) 0.1 else it }
            st.trail = anchor
        } else if (st.trail?.let { Geo.distanceM(it.first, it.second, v.lat, v.lng) > TRAIL_KEEP_M } == true) {
            st.trail = null
        }

        val own = if (v.source == SourceIds.DPMUL) null else v.heading?.takeIf { it != 0.0 }
        val h = own ?: st.heading
        return if (h != v.heading || st.trail != v.trail || st.movedMs != v.movedAtMs) {
            v.copy(heading = h, trail = st.trail, movedAtMs = st.movedMs)
        } else v
    }

    private companion object {
        const val STEP_M = 8.0
        const val JUMP_M = 800.0
        const val TRAIL_KEEP_M = 300.0
        const val MAX_POINTS = 12
        const val MAX_STATES = 3_000
        const val PRUNE_EVERY_MS = 60_000L
        const val STATE_TTL_MS = 10 * 60_000L
    }
}

/**
 * Drží poslední odpověď serveru (`/api/vehicles`), obohacuje vozy o spoje z jízdního řádu a skládá [Fleet].
 * Slučování zdrojů dělá server (nejčerstvější poloha, doplnění chybějících údajů, mazání "duchů").
 */
class VehicleHub(
    private val api: VehicleApi,
    private val scope: CoroutineScope,
    /** Dřívější cache poloh na disku; už se neukládá, soubor se jen smaže. */
    private val cacheFile: File? = null,
    private val timetable: () -> Timetable?,
) {
    private val headings = HeadingTracker()
    private val fetchMutex = Mutex()

    @Volatile
    var fleet: Fleet = Fleet.EMPTY
        private set

    @Volatile
    private var lastSuccessMs = 0L

    /** Od kdy dotazy na server v kuse selhávají (0 = poslední dotaz prošel). */
    @Volatile
    private var failingSinceMs = 0L

    /** Kdy naposledy proběhl skutečný dotaz (na rozdíl od [lastFetchMs] ho změna sítě nenuluje). */
    @Volatile
    private var lastAttemptMs = 0L

    /** Kdy skončil poslední dotaz (úspěšný i neúspěšný); slouží k tomu, aby se souběžná volání nepřetáčela za sebou. */
    @Volatile
    private var lastFetchMs = 0L

    /** Poslední odpověď serveru (vozy už mají směr z [HeadingTracker]). */
    @Volatile
    private var snapshot: ApiSnapshot? = null

    // vozy obohacené o spoje; přepočítává se jen při nové odpovědi nebo novém jízdním řádu
    @Volatile private var enriched: List<Vehicle> = emptyList()
    @Volatile private var enrichedStamp = -1L
    @Volatile private var enrichedFor: Timetable? = null

    /**
     * Číslo vlaku → linka z minulého běhu (malý soubor, načte se hned při startu). Než se dočte celý jízdní řád
     * (sekundy), mají tak vlaky ze SŽ linku (U32, Ex6) místo "Os 9780" ze serveru.
     */
    @Volatile private var quickTrainLines: Map<String, String> = emptyMap()
    @Volatile private var quickEnriched: List<Vehicle> = emptyList()
    @Volatile private var quickStamp = -1L
    @Volatile private var quickFor: Map<String, String>? = null

    @Volatile
    private var initialFetchDone = false

    /** Aspoň jednou server odpověděl (na rozdíl od [initialFetchDone], které se nastaví i po vzdání startovních pokusů). */
    @Volatile
    private var everSucceeded = false

    /** Poslední dotaz na server selhal (polohy se zatím drží z minula). */
    val isFailing: Boolean get() = lastError != null

    @Volatile
    private var lastError: String? = null

    private val _updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Tok upozorňující na aktualizaci vozidel (z cache nebo po dokončení dotazu). */
    val updates: SharedFlow<Unit> = _updates.asSharedFlow()

    /** Vypnuté zdroje; ukládají se vypnuté (ne zapnuté), aby nový zdroj ze serveru byl rovnou zapnutý. */
    @Volatile
    private var disabledSourceIds: Set<String> = emptySet()

    @Synchronized
    fun setDisabledSources(ids: Set<String>) {
        if (ids == disabledSourceIds) return
        disabledSourceIds = ids.toSet()
        lastSuccessMs = 0L
        // výběr se projeví hned z poslední odpovědi, bez čekání na síť
        val snap = snapshot
        fleet = if (snap == null) Fleet.EMPTY else runCatching { build(snap, System.currentTimeMillis()) }.getOrDefault(Fleet.EMPTY)
    }

    /** Tabulka linek vlaků z minulého běhu (viz [quickTrainLines]); vozy se hned přepočítají z poslední odpovědi. */
    fun setQuickTrainLines(table: Map<String, String>) {
        quickTrainLines = table
        if (timetable() == null) rebuildFromSnapshot()
    }

    /** Jízdní řád se právě načetl: vozy se hned obohatí (linky vlaků, spoje) z poslední odpovědi, bez čekání na další dotaz. */
    fun onTimetableLoaded() = rebuildFromSnapshot()

    private fun rebuildFromSnapshot() {
        if (snapshot == null) return
        // snapshot až uvnitř: mezitím mohla doběhnout novější odpověď
        scope.launch(Dispatchers.Default) { snapshot?.let { runCatching { rebuild(it, System.currentTimeMillis()) } } }
    }

    /**
     * Zdroje do nastavení: tak, jak je hlásí server (nový zdroj se objeví sám, bez úpravy appky), seřazené
     * podle názvu. Než přijde první odpověď, aspoň známé zdroje ([SOURCE_NAMES]).
     */
    fun sourceOptions(): List<VehicleSourceOption> {
        val fromServer = snapshot?.sources.orEmpty()
        if (fromServer.isEmpty()) return SOURCE_NAMES.map { (id, name) -> VehicleSourceOption(id = id, name = name) }
        return fromServer
            .distinctBy { it.id }
            .map { VehicleSourceOption(id = it.id, name = it.name.ifBlank { SOURCE_NAMES[it.id] ?: it.id }, desc = it.desc) }
            .sortedBy { it.name.lowercase() }
    }

    fun sourceName(id: String): String = snapshot?.sources?.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() } ?: SOURCE_NAMES[id] ?: id

    /**
     * Zeptá se serveru a vrátí sloučený stav. S [maxAgeMs] > 0 vrátí poslední stav, pokud je dost čerstvý.
     * Dotazy nechodí častěji než jednou za [MIN_FETCH_INTERVAL_MS], i když se refresh volá víckrát (návrat do appky,
     * polling, změna nastavení). Když server nejde, drží se poslední známé polohy jen [KEEP_MS] (zdroje se označí jako zastaralé). Výjimku vyhodí jen tehdy, když server ještě nikdy neodpověděl.
     */
    suspend fun refresh(maxAgeMs: Long = 0): Fleet {
        val now = System.currentTimeMillis()
        if (maxAgeMs > 0 && fleet !== Fleet.EMPTY && lastSuccessMs > 0 && now - lastSuccessMs < maxAgeMs) return fleet
        return fetchMutex.withLock {
            val t = System.currentTimeMillis()
            // souběžné volání už mohlo dotaz udělat (úspěšný i neúspěšný) – nečekat za něj znovu na další timeout
            if (t - lastFetchMs < MIN_FETCH_INTERVAL_MS) {
                if (fleet !== Fleet.EMPTY) return@withLock fleet
                if (snapshot == null && lastError != null) throw IllegalStateException(lastError)
            }
            // dlouho žádný dotaz (appka byla na pozadí): starší selhání se do výpadku nepočítá, ať první selhání po
            // návratu mapu nevyprázdní
            if (lastAttemptMs > 0 && t - lastAttemptMs > FAIL_STREAK_GAP_MS) failingSinceMs = 0L
            // po pauze (pozadí, uspaný telefon) jsou pooled spojení skoro jistě mrtvá (NAT / server je zavřel, proces
            // byl zmražený) a dotaz by na nich visel až do záložního pokusu / timeoutu; nové spojení stojí jen handshake
            if (lastAttemptMs > 0 && t - lastAttemptMs > IDLE_RESET_MS) api.resetConnections()
            try {
                val raw = withContext(Dispatchers.IO) { api.fetch() }
                // směry tisíců vozů mimo hlavní vlákno
                val snap = withContext(Dispatchers.Default) { raw.copy(vehicles = raw.vehicles.map { headings.track(it) }) }
                snapshot = snap
                lastError = null
                initialFetchDone = true
                everSucceeded = true
                lastSuccessMs = System.currentTimeMillis()
                failingSinceMs = 0L
                withContext(Dispatchers.Default) { rebuild(snap, System.currentTimeMillis()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                if (failingSinceMs == 0L) failingSinceMs = System.currentTimeMillis()
                Log.w(TAG, "dotaz na server poloh selhal: ${e.message}")
                val old = snapshot ?: throw IllegalStateException(e.message ?: "Server poloh neodpovídá")
                withContext(Dispatchers.Default) { rebuild(old, System.currentTimeMillis()) }
            } finally {
                lastFetchMs = System.currentTimeMillis()
                lastAttemptMs = lastFetchMs
            }
        }
    }

    /**
     * Síť se objevila / změnila (appka mohla startovat bez připojení, přepnutí Wi-Fi ↔ data): zahodí stará spojení
     * a hned zkusí stáhnout polohy, bez čekání na další kolo pollingu.
     */
    fun onNetworkAvailable() {
        api.resetConnections()
        lastFetchMs = 0L
        scope.launch(Dispatchers.IO) { runCatching { refresh() } }
    }

    @Synchronized
    private fun rebuild(snap: ApiSnapshot, now: Long): Fleet {
        // přepočet ze staré odpovědi (na pozadí po načtení jízdního řádu) doběhl až po novější: vozy by skočily zpět
        // (identita, ne čas příjmu: hodiny telefonu se můžou posunout zpět)
        if (snap !== snapshot) return fleet
        val result = build(snap, now)
        fleet = result
        _updates.tryEmit(Unit)
        return result
    }

    private fun build(snap: ApiSnapshot, now: Long): Fleet {
        val disabled = disabledSourceIds
        val active = snap.sources.filter { it.id !in disabled }
        if (disabled.isNotEmpty() && active.isEmpty()) return Fleet.EMPTY

        // server nedostupný: poslední polohy se drží jen krátce (KEEP_MS), pak se zahodí.
        // Považovat zdroje za zastaralé až po úspěšném prvním stažení nebo po selhání opakovaných pokusů při startu.
        val serverStale = initialFetchDone && (now - snap.receivedMs > SERVER_STALE_MS)
        // Jedno selhání (po návratu z pozadí je poslední odpověď stará a spojení mrtvé) mapu nevyprázdní: zahodí se až
        // po [FAIL_GRACE_MS] neúspěchů v kuse. Dřív vozy zmizely a o pár sekund později se objevily zpátky se skokem.
        val failing = failingSinceMs
        val dropped = now - snap.receivedMs > KEEP_MS && (failing == 0L || now - failing > FAIL_GRACE_MS)

        val vehicles = if (dropped) emptyList() else {
            val all = enrichedVehicles(snap, timetable())
            val filtered = all.filter { v -> v.ageSec(now) <= (if (v.train) 900 else 600) }
            if (disabled.isEmpty()) filtered
            else filtered.filter { v -> v.sources.ifEmpty { listOf(v.source) }.any { it !in disabled } }
        }
        val reports = active.map { report(it, snap, serverStale, dropped) }
        return Fleet(vehicles, reports, SourceLabel.build(reports), warningCount(reports))
    }

    private fun report(s: ApiSource, snap: ApiSnapshot, serverStale: Boolean, dropped: Boolean): SourceReport {
        val segments = SOURCE_SEGMENTS[s.id] ?: Segment.entries.toSet()
        val health = if (serverStale && s.health == Health.LIVE) Health.STALE else s.health
        val stale: Set<Segment> = when (health) {
            Health.DOWN -> emptySet()
            Health.STALE -> segments
            Health.LIVE -> if (s.id == SourceIds.DUK && snap.outage) segments else emptySet()
        }
        return SourceReport(
            id = s.id,
            name = s.name.ifBlank { SOURCE_NAMES[s.id] ?: s.id },
            priority = s.priority,
            segments = segments,
            health = health,
            staleSegments = stale,
            heldCount = if (s.id == SourceIds.DUK) snap.held else 0,
            vehicleCount = if (dropped) 0 else s.vehicles,
        )
    }

    private fun enrichedVehicles(snap: ApiSnapshot, tt: Timetable?): List<Vehicle> {
        if (tt == null) return withQuickTrainLines(snap)
        if (enrichedStamp != snap.receivedMs || enrichedFor !== tt) {
            val batch = LineKinds.Batch()
            enriched = withTerminus(snap.vehicles.map { TripEnricher.enrich(it, tt, batch) }, tt)
            LineKinds.applyBatch(batch)
            enrichedStamp = snap.receivedMs
            enrichedFor = tt
        }
        return enriched
    }

    /**
     * Označí vozy stojící v točně podle přiřazeného spoje (čas se posouvá, takže se počítá s každou dávkou): přímo
     * u zastávky ([TERMINUS_MARK_RADIUS_M]), nebo dál v točně ([LAYOVER_RADIUS_M]), když stojí ve frontě za jiným
     * žlutým vozem ([TERMINUS_QUEUE_GAP_M], i řetězem).
     */
    private fun withTerminus(vs: List<Vehicle>, tt: Timetable): List<Vehicle> {
        fun atTerminus(v: Vehicle, radius: Double): Boolean {
            if (v.tid == 0 || v.state == 255) return false
            val l = runCatching { timetableLayover(v, tt, v.tid, radiusM = radius) }.getOrNull() ?: return false
            return l.kind == Layover.Kind.AT_START || l.kind == Layover.Kind.AT_END
        }
        val marked = BooleanArray(vs.size) { atTerminus(vs[it], TERMINUS_MARK_RADIUS_M) }
        if (marked.none { it }) return vs
        // ve frontě: v točně podle jízdního řádu, nebo prostě stojí (spoj z JŘ nesedí: přiřazený další spoj, jiný čas)
        val nowMs = System.currentTimeMillis()
        fun still(v: Vehicle) = v.state != 255 && (v.movedAtMs == 0L || nowMs - v.movedAtMs > TERMINUS_STILL_MS)
        val queue = vs.indices.filter { !marked[it] && (still(vs[it]) || atTerminus(vs[it], LAYOVER_RADIUS_M)) }.toMutableList()
        var changed = true
        while (changed && queue.isNotEmpty()) {
            changed = false
            val it = queue.iterator()
            while (it.hasNext()) {
                val i = it.next()
                val v = vs[i]
                if (vs.indices.any { j -> marked[j] && Geo.distanceM(v.lat, v.lng, vs[j].lat, vs[j].lng) <= TERMINUS_QUEUE_GAP_M }) {
                    marked[i] = true; it.remove(); changed = true
                }
            }
        }
        return vs.mapIndexed { i, v -> if (marked[i]) v.copy(atTerminus = true) else v }
    }

    private fun withQuickTrainLines(snap: ApiSnapshot): List<Vehicle> {
        val table = quickTrainLines
        if (table.isEmpty()) return snap.vehicles
        if (quickStamp != snap.receivedMs || quickFor !== table) {
            quickEnriched = snap.vehicles.map { v ->
                // SŽ dává v cis číslo vlaku; PID vlaky už linku mají
                if (!v.train || v.source != SourceIds.TRAIN) v
                else TrainVariants.lineFor(v.cis) { table[it] }?.let { v.copy(line = it) } ?: v
            }
            quickStamp = snap.receivedMs
            quickFor = table
        }
        return quickEnriched
    }

    /** Držené polohy se nehlásí, když jejich zastaralé segmenty čerstvě pokrývá jiný zdroj. */
    private fun warningCount(reports: List<SourceReport>): Int = reports.sumOf { r ->
        val covered = r.staleSegments.isNotEmpty() && r.staleSegments.all { seg ->
            reports.any { o -> o !== r && o.health == Health.LIVE && seg in o.segments && seg !in o.staleSegments }
        }
        if (covered) 0 else r.heldCount
    }

    init {
        // starý soubor s polohami z minula už se nepoužívá: po startu se nikdy nezobrazují staré polohy
        cacheFile?.let { runCatching { it.delete() } }
        // Okamžitě při startu spustit refresh na pozadí; při neúspěchu zopakovat s krátkým odstupem
        scope.launch(Dispatchers.IO) {
            var attempts = 0
            while (!everSucceeded && attempts < STARTUP_MAX_ATTEMPTS) {
                attempts++
                runCatching { refresh() }
                if (everSucceeded) break
                if (attempts == STARTUP_GIVE_UP_STALE_AFTER && !initialFetchDone) {
                    // po pár neúspěších označit polohy z cache jako zastaralé, ale dál zkoušet
                    initialFetchDone = true
                    snapshot?.let { snap ->
                        withContext(Dispatchers.Default) { rebuild(snap, System.currentTimeMillis()) }
                    }
                }
                // víc než MIN_FETCH_INTERVAL_MS, jinak by se další pokus zahodil jako "příliš brzy"
                delay((MIN_FETCH_INTERVAL_MS + 1_000L * attempts).coerceAtMost(8_000L))
            }
            initialFetchDone = true
        }
    }

    private companion object {
        const val TAG = "VehicleHub"
        const val MIN_FETCH_INTERVAL_MS = 2_000L
        const val STARTUP_MAX_ATTEMPTS = 15
        const val STARTUP_GIVE_UP_STALE_AFTER = 3
        const val SERVER_STALE_MS = 20_000L
        /** Jak dlouho se po výpadku serveru drží poslední polohy v paměti (krátký škytnutí sítě); pak se mapa vyprázdní. */
        const val KEEP_MS = 30_000L
        /** Jak dlouho musí dotazy selhávat v kuse, než se zahodí polohy starší než [KEEP_MS]. */
        const val FAIL_GRACE_MS = 15_000L
        /** Mezera mezi dotazy, po které se dosavadní řada selhání nepočítá (polling stál, appka na pozadí). */
        const val FAIL_STREAK_GAP_MS = 20_000L
        /** Mezera mezi dotazy (polling běží po ~6 s), po které se pooled spojení před dalším dotazem zahodí. */
        const val IDLE_RESET_MS = 20_000L

        /** Názvy známých zdrojů, jen než přijde první odpověď serveru (seznam zdrojů je ze serveru). */
        val SOURCE_NAMES = linkedMapOf(
            SourceIds.DPMUL to "DPMÚL",
            SourceIds.DUK to "DÚK",
            SourceIds.DPMD to "DPMD",
            SourceIds.TRAIN to "Správa Železnic",
            SourceIds.PID to "PID",
        )

        val SOURCE_SEGMENTS = mapOf(
            SourceIds.DPMUL to setOf(Segment.CITY),
            SourceIds.DUK to setOf(Segment.CITY, Segment.REGIONAL),
            SourceIds.DPMD to setOf(Segment.CITY),
            SourceIds.TRAIN to setOf(Segment.REGIONAL),
            SourceIds.PID to setOf(Segment.CITY, Segment.REGIONAL),
        )
    }
}
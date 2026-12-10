package com.vasik96.spojeuk

import java.time.LocalDate
import java.time.LocalDateTime

// ───────────────────────── jízdní řády ─────────────────────────

/**
 * Druhy dopravy pro hledání spojení: stejné kategorie a stejný dialog jako filtr mapy (bus vč. trolejbusů,
 * tramvaj, metro, vlak). Prázdný výběr se bere jako „vše“ (jinak by hledání nikdy nic nenašlo).
 */
data class ModeFilter(val cats: Set<MapCategory>) {
    val isAll: Boolean get() = cats.isEmpty() || cats.size == MapCategory.entries.size

    fun accepts(c: MapCategory): Boolean = isAll || c in cats

    companion object {
        val ALL = ModeFilter(MapCategory.entries.toSet())
    }
}

data class Stop(
    val id: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    val place: String = name,
    val inreg: Boolean = true,
) {
    val hasCoords: Boolean get() = lat != 0.0 || lng != 0.0
}

data class DbTrip(
    val id: Int,
    val line: String,
    val agency: String,
    val cis: String,
    val num: String,
    val head: String,
    val svc: Int,
    val wheel: Int,
    val t0: Int,
    val t1: Int,
    /**
     * Vlak z CZPTT (trip_id začíná "czptt:"); num je u něj číslo vlaku, cis prázdné. Samotné GTFS trip_id (gid) se
     * v paměti nedrží (statisíce dlouhých řetězců, desítky MB, kvůli nim běžel GC až na hranici haldy a zasekával UI):
     * pro tvary tras se čte z DB přes [Timetable.gidOf].
     */
    val isTrain: Boolean = false,
)

data class SvcInfo(val id: Int, val dow: String, val d0: String, val d1: String)
data class SvcDateInfo(val svc: Int, val date: String, val type: Int)

/** Zastávky a časy jednoho spoje. */
data class TripTimes(val stops: IntArray, val arr: IntArray, val dep: IntArray)

// ───────────────────────── vyhledané spojení ─────────────────────────

data class Leg(
    val kind: String, // "ride" | "walk"
    val fromStop: Int,
    val toStop: Int,
    var dep: Int,
    var arr: Int,
    val tid: Int = 0,
    val stops: List<Triple<Int, Int, Int>> = emptyList(), // stopId, arr, dep
    val t0: Int = 0,
    val t1: Int = 0,
)

/** Jeden přestup mezi dvěma jízdami spojení. */
data class TransferInfo(
    val at: String,            // "Zastávka" nebo "Zastávka A → Zastávka B" (při přesunu pěšky)
    val waitMin: Int,          // čekání v min
    val walkMin: Int? = null,  // chůze mezi zastávkami v min
)

data class Journey(
    val departure: String,
    val arrival: String,
    val line: String,
    val line2: String? = null,
    val destination: String,
    val agency: String,
    var delay: Int = 0,
    var realtime: Boolean = false,
    var lowFloor: Boolean = false,
    val stopsCount: Int? = null,
    val transferAt: String? = null,
    val transferWait: Int? = null,
    val trip: String,
    val trip2: String? = null,
    val sortKey: Int = 0,
    val day: LocalDate = todayPrague(),
    val rawLegs: List<Leg> = emptyList(),
    val transfers: Int = if (line2 != null) 1 else 0,
    val lines: List<String> = listOf(line),               // všechny linky v pořadí jízd
    val transferList: List<TransferInfo> = emptyList(),   // všechny přestupy v pořadí
    val cis: String = "",
    val boardWalkMin: Int? = null,      // chůze před prvním spojem
    val boardStopName: String? = null,  // kam se jde pěšky
    val transferWalkMin: Int? = null,   // chůze mezi spoji
    var routeStops: List<String> = emptyList(),
    /** Živá zpoždění jízd v min (index v [rawLegs] → zpoždění), z doby hledání. */
    var legDelays: Map<Int, Int> = emptyMap(),
    /**
     * Odjezd prvního spoje podle JŘ (s od půlnoci [day]). Z něj vychází všechno, co uživatel vidí jako odjezd:
     * čas na kartě, odpočet, štítek dne, doba trvání, "minulé" spojení. Úvodní chůze se do nich nepočítá
     * (stejně jako chůze z GPS), ukazuje ji jen řádek "X min pěšky na …".
     */
    val rideSec: Int = sortKey,
) {
    /** Odchod včetně úvodní chůze: jen pro řazení, [prune] a dohledávání dalších/dřívějších spojení. */
    val dep: Int get() = sortKey
    val arr: Int get() = sortKey + totalMinutes * 60
    val isTransfer get() = transfers > 0
    val key get() = "$sortKey|$departure|$arrival|$line|$trip|$line2|$trip2|$transferAt|${lines.joinToString(",")}|$day"
    /** Zobrazená doba: od odjezdu spoje ([rideSec]) do příjezdu, bez úvodní chůze. */
    val durationMinutes: Int get() = minutesUntilArrival(rideSec)
    /** Celá doba od odchodu ([sortKey], i s úvodní chůzí) do příjezdu: jen pro [arr] a [arrivalKey]. */
    private val totalMinutes: Int get() = minutesUntilArrival(sortKey)
    private fun minutesUntilArrival(fromSec: Int): Int {
        var duration = tm(arrival) - (fromSec / 60) % 1440
        if (duration < 0) duration += 1440
        return duration
    }
    val arrivalKey get() = sortKey + totalMinutes
    /** Odchod včetně úvodní chůze: řazení, [prune], moreLater/moreEarlier. Pro zobrazení [rideDepDt]. */
    val depDt: LocalDateTime get() = day.atStartOfDay().plusSeconds(sortKey.toLong())
    /** Odjezd prvního spoje (datum + čas): odpočet, štítek dne, "minulé" spojení. */
    val rideDepDt: LocalDateTime get() = day.atStartOfDay().plusSeconds(rideSec.toLong())
}

data class VehicleTripInfo(
    val finalStop: String?,
    val nextStop: String?,
    /** Vůz stojí na konečné / v točně (nebo spoj ještě nevyjel); null = je na trase. */
    val layover: Layover? = null,
)

/** Stání vozu mimo jízdu: na výchozí zastávce před odjezdem, nebo na konečné po dojezdu. */
data class Layover(
    val kind: Kind,
    /** Zastávka, kde vůz stojí (výchozí / konečná). */
    val stop: String?,
    /** Kdy vyjede (epoch ms, jízdní řád + kladné zpoždění); null = neznámo (po dojezdu další spoj neznáme). */
    val departAtMs: Long?,
) {
    enum class Kind {
        /** Stojí na výchozí zastávce (v točně) a čeká na odjezd. */
        AT_START,
        /** Spoj podle JŘ ještě nevyjel, vůz ale na výchozí zastávce není (přejezd, odstavná plocha). */
        BEFORE_START,
        /** Dojel na konečnou. */
        AT_END,
    }
}

// ───────────────────────── živé polohy ─────────────────────────

/** Část dopravy, kterou zdroj pokrývá. Podle ní se rozhoduje, které zdroje si "konkurují". */
enum class Segment(val label: String) {
    CITY("MHD"),
    REGIONAL("regionální doprava"),
}

/** Jak spolehlivě je vůz přiřazen ke spoji z jízdního řádu. */
enum class TripMatch { NONE, HEURISTIC, EXACT }

/**
 * Jedna poloha vozu, nezávislá na zdroji (sloučená serverem). [tid], [tripMatch] a (u heuristiky)
 * [cis]/[trip] doplní později VehicleHub.
 */
data class Vehicle(
    val source: String,
    val lat: Double,
    val lng: Double,
    var line: String,
    val delay: Int,                 // minuty
    val observedAtMs: Long,         // kdy vůz tuto polohu skutečně vyslal
    val id: Int = 0,
    val trip: String = "",
    val cis: String = "",
    val destination: String = "",
    val agency: String = "",
    val segment: Segment = Segment.CITY,
    val state: Int = 0,
    val train: Boolean = false,
    val accessible: Boolean? = null,
    val airConditioned: Boolean? = null,
    val heading: Double? = null,
    val hasTimestamp: Boolean = true,
    val tid: Int = 0,
    val tripMatch: TripMatch = TripMatch.NONE,
    val station: Int = 0,
    val finalStation: Int = 0,
    /** Zdroje, ze kterých server polohu sloučil (první = ten, jehož poloha vyhrála). */
    val sources: List<String> = emptyList(),
    /** ID vozu v jednotlivých zdrojích ("dpmul:451", "duk:300451"). */
    val ids: List<String> = emptyList(),
    /** Stabilní klíč vozu ze serveru: stejný i když se vítězný zdroj změní (DPMÚL 451 ↔ DÚK 300451). */
    val serverUid: String = "",
    /** Druh dopravy ze serveru: bus | tram | metro | trolleybus | train | ferry | funicular (prázdné = starší server). */
    val mode: String = "",
    val christmas: Boolean = false,
    /** Stojí v točně (na výchozí zastávce před odjezdem / na konečné po dojezdu): žlutý obrys štítku na mapě. */
    val atTerminus: Boolean = false,
    /**
     * Poloha vozu před (aspoň ~20 m) touto polohou, ze sledování pohybu v [HeadingTracker]. Slouží ke zjištění
     * směru jízdy po trase spoje (nezávisle na zatáčkách) tam, kde zdroj azimut nedává (DPMÚL).
     */
    val trail: Pair<Double, Double>? = null,
    /** Kdy se vůz naposledy posunul (aspoň pár metrů), z [HeadingTracker]; 0 = neznámo. */
    val movedAtMs: Long = 0L,
) {
    init {
        if (id == 200 && (source == "duk" || source == "dpmul")) {
            line = "X"
        }
    }

    /** Stabilní klíč napříč zdroji (čísla vozů se mezi zdroji mohou překrývat). */
    val uid: String get() = serverUid.ifEmpty { "$source:" + if (id != 0) id.toString() else "$lat,$lng" }

    fun ageSec(nowMs: Long = System.currentTimeMillis()): Long = maxOf(0L, (nowMs - observedAtMs) / 1000)
}

/** Vrací základní číslo ústeckého vozu bez předpony '30' a nul (např. 300451 -> 451, 301212 -> 1212, 451 -> 451). */
fun baseVehicleId(id: Int): Int {
    if (id <= 0) return 0
    val s = id.toString()
    if (s.length >= 4 && s[0] == '3' && s[1] == '0') {
        val rest = s.substring(2).dropWhile { it == '0' } // substring(2): 3 -> 30
        if (rest.isNotEmpty()) {
            val base = rest.toIntOrNull()
            if (base != null && base > 0) return base
        }
    }
    return id
}

private fun Vehicle.isUstiSource() =
    source == SourceIds.DUK || source == SourceIds.DPMUL || SourceIds.DUK in sources || SourceIds.DPMUL in sources

/**
 * Stejný fyzický vůz podle čísla, i když ho jednou hlásí DÚK (300451) a jindy DPMÚL (451). Jen mezi ústeckými
 * zdroji: čísla vozů jiných dopravců (PID, PMDP…) se s nimi překrývají, takže by se jinak spároval vůz z Prahy.
 */
fun sameVehicleById(a: Vehicle, b: Vehicle): Boolean {
    if (a.id == 0 || b.id == 0) return false
    if (a.source == b.source) return a.id == b.id
    return a.isUstiSource() && b.isUstiSource() && sameVehicleId(a.id, b.id)
}

/** Porovná dvě ID vozidel s ohledem na možný kód ústeckého MHD DÚK (předpona 30). */
fun sameVehicleId(id1: Int, id2: Int): Boolean {
    if (id1 <= 0 || id2 <= 0) return false
    if (id1 == id2) return true
    return baseVehicleId(id1) == baseVehicleId(id2)
}
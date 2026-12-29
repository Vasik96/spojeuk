package com.vasik96.spojeuk

import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.cos

// Napojení [TrainSlots] na data mapy: posuny vlaků se spočítají hned s každou dávkou poloh, ještě před [MotionHub].

private const val M_PER_DEG = 111_320.0
private val K = cos(Math.toRadians(50.3))   // jedna projekce pro celé Česko: chyba měřítka pár procent
private const val ROUTE_WAIT_MS = 2_000L

private class RouteTrack(private val path: PathMeasure) : SlotTrack {
    override val length get() = path.totalMeters
    override fun project(x: Double, y: Double): Double? =
        path.project(LatLng(y / M_PER_DEG, x / (M_PER_DEG * K)), maxOffset = 150.0, isTrain = true)?.s
    override fun at(s: Double): Pair<Double, Double> {
        val p = path.pointAt(s.coerceIn(0.0, path.totalMeters))
        return (p.longitude * M_PER_DEG * K) to (p.latitude * M_PER_DEG)
    }
    override fun nearStop(s: Double, reach: Double) = path.stopDistances.any { kotlin.math.abs(it - s) <= reach }
}

/** Posuny poloh (stupně šířky, stupně délky) podle klíče vozu; vozy, které se neposouvají, chybí. */
internal suspend fun trainSlotOffsets(
    slots: TrainSlots,
    routes: VehicleRoutes,
    vehicles: List<Pair<String, Vehicle>>,
): Map<String, Pair<Double, Double>> {
    val trains = vehicles.filter { it.second.train }
    val byKey = trains.toMap()
    val groups = slots.groups(
        trains.map { (k, v) -> SlotTrain(k, v.lng * M_PER_DEG * K, v.lat * M_PER_DEG) },
        android.os.SystemClock.elapsedRealtime(),
    )
    // na trasy se chvíli počká, ať se vlaky objeví rovnou rozestavené; co se nestihne, doplní další dávka
    val tracks = HashMap<String, SlotTrack>()
    withTimeoutOrNull(ROUTE_WAIT_MS) {
        for (t in groups.flatten()) {
            val path = try {
                routes.get(byKey.getValue(t.key))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (path != null) tracks[t.key] = RouteTrack(path)
        }
    }
    return slots.place(groups) { tracks[it] }
        .filterValues { it.dx != 0.0 || it.dy != 0.0 }
        .mapValues { (_, s) -> (s.dy / M_PER_DEG) to (s.dx / (M_PER_DEG * K)) }
}

package com.vasik96.spojeuk

import android.annotation.SuppressLint
import android.location.Location
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.awaitCancellation

/**
 * Zahazuje nesmyslné skoky vlastní polohy (poloha z Wi-Fi / vysílačů o pár set metrů vedle, typicky přes řeku).
 * [timeMs] = monotónní čas fixu, [accuracy] = udávaná přesnost v metrech.
 */
internal class LocationFilter {
    private var lat = 0.0
    private var lng = 0.0
    private var accuracy = 0f
    private var timeMs = Long.MIN_VALUE
    private var jumps = 0

    fun accept(newLat: Double, newLng: Double, newAccuracy: Float, newTimeMs: Long): Boolean {
        if (timeMs != Long.MIN_VALUE) {
            if (newTimeMs < timeMs) return false
            val dt = (newTimeMs - timeMs) / 1000.0
            if (dt < STALE_S) {
                // o hodně méně přesný fix hned po přesném: počkat na lepší
                if (dt < COARSE_HOLD_S && newAccuracy > maxOf(COARSE_M, accuracy * 2.5f)) return false
                // dál, než se dá za tu dobu dojet i s oběma nepřesnostmi
                val d = haversineMeters(LatLng(lat, lng), LatLng(newLat, newLng))
                if (d - newAccuracy - accuracy > MAX_SPEED_MS * dt + SLACK_M && ++jumps < CONFIRM_JUMPS) return false
            }
        }
        lat = newLat; lng = newLng; accuracy = newAccuracy; timeMs = newTimeMs; jumps = 0
        return true
    }

    private companion object {
        const val STALE_S = 30.0
        const val COARSE_HOLD_S = 15.0
        const val COARSE_M = 40f
        const val MAX_SPEED_MS = 55.0   // ~200 km/h (vlak)
        const val SLACK_M = 30.0
        /** Po tolika "skocích" za sebou se věří novému místu (špatný byl ten starý). */
        const val CONFIRM_JUMPS = 4
    }
}

/**
 * Vlastní poloha pro obě mapy: fused provider Google Play Services s vysokou přesností (jako Mapy Google), filtrovaná
 * [LocationFilter]. Běží jen když [enabled] a appka je vidět.
 */
@SuppressLint("MissingPermission")
@Composable
internal fun rememberMyLocation(enabled: Boolean): State<Location?> {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val location = remember { mutableStateOf<Location?>(null) }
    val filter = remember { LocationFilter() }
    LaunchedEffect(enabled, lifecycle) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val client = LocationServices.getFusedLocationProviderClient(context)
            val callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    for (l in result.locations) {
                        if (filter.accept(l.latitude, l.longitude, l.accuracy, l.elapsedRealtimeNanos / 1_000_000)) location.value = l
                    }
                }
            }
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
                .setMinUpdateIntervalMillis(500L)
                .build()
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            try {
                awaitCancellation()
            } finally {
                client.removeLocationUpdates(callback)
            }
        }
    }
    return location
}

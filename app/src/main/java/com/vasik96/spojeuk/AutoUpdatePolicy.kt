package com.vasik96.spojeuk

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.edit

class AutoUpdatePolicy(private val context: Context) {
    private val prefs = context.getSharedPreferences("auto_update_prefs", Context.MODE_PRIVATE)

    var lastSuccessMs: Long
        get() = prefs.getLong("last_success_ms", 0L)
        set(v) = prefs.edit { putLong("last_success_ms", v) }

    var lastTimetableUpdateMs: Long
        get() = prefs.getLong("last_timetable_update_ms", 0L).let {
            if (it == 0L) {
                val f = java.io.File(java.io.File(context.filesDir, "spojeuk"), "static.sqlite")
                if (f.exists()) f.lastModified() else 0L
            } else it
        }
        set(v) = prefs.edit { putLong("last_timetable_update_ms", v) }

    var lastShapesUpdateMs: Long
        get() = prefs.getLong("last_shapes_update_ms", 0L).let {
            if (it == 0L) {
                val f = java.io.File(java.io.File(context.filesDir, "spojeuk"), "shapes.sqlite")
                if (f.exists()) f.lastModified() else 0L
            } else it
        }
        set(v) = prefs.edit { putLong("last_shapes_update_ms", v) }

    var lastRealtimeUpdateMs: Long
        get() = prefs.getLong("last_realtime_update_ms", 0L).let {
            if (it == 0L) {
                val f = java.io.File(context.filesDir, "last_vehicles.json")
                if (f.exists()) f.lastModified() else 0L
            } else it
        }
        set(v) = prefs.edit { putLong("last_realtime_update_ms", v) }

    var lastOsrmClearMs: Long
        get() = prefs.getLong("last_osrm_clear_ms", 0L)
        set(v) = prefs.edit { putLong("last_osrm_clear_ms", v) }

    fun isDue(now: Long = System.currentTimeMillis()): Boolean =
        now - lastSuccessMs >= INTERVAL_MS

    /** Volitelné: GTFS je velký, ať se netahá přes mobilní data. */
    fun isOnUnmeteredNetwork(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    var timetableStagedMs: Long
        get() = prefs.getLong("timetable_staged_ms", 0L)
        set(v) = prefs.edit { putLong("timetable_staged_ms", v) }

    fun timetableStagedRecently(now: Long = System.currentTimeMillis()): Boolean =
        now - timetableStagedMs < INTERVAL_MS

    /** Poslední kontrola, jestli na GitHubu není novější jízdní řád (jen malý gtfs.json; DB se stahuje při změně). */
    var timetableCheckedMs: Long
        get() = prefs.getLong("timetable_checked_ms", 0L)
        set(v) = prefs.edit { putLong("timetable_checked_ms", v) }

    fun timetableCheckDue(now: Long = System.currentTimeMillis()): Boolean =
        now - timetableCheckedMs !in 0 until TIMETABLE_CHECK_MS

    companion object {
        const val INTERVAL_MS = 72L * 60 * 60 * 1000

        /**
         * Jízdní řád se na serveru staví denně a dopravci mezitím mění čísla vlaků (výluky, NAD: R14 jezdil jako 1333,
         * od 2. 12. jako 101333). Appka s daty starými 3+ dny vlak podle čísla nenašla (bez linky i trasy), web ano.
         */
        const val TIMETABLE_CHECK_MS = 6L * 60 * 60 * 1000

        /** Na mobilních datech (13 MB) se nový jízdní řád stáhne, až když je ten v telefonu takhle starý. */
        const val METERED_MAX_AGE_MS = 2L * 24 * 60 * 60 * 1000
    }
}
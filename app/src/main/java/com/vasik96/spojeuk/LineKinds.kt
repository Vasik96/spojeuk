package com.vasik96.spojeuk

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * Druh dopravy linek, který jízdní řád nemá (GTFS bez route_type: trolejbus i mimopražská tramvaj jsou v něm
 * "autobus"). Server u živých vozů posílá `mode`; jakmile se vůz spáruje se spojem, zapamatuje se druh pro
 * dvojici dopravce + linka a odjezdy, výsledky hledání i trasy spojů z jízdního řádu pak mají správnou barvu.
 *
 * Jeden autobus na trolejbusové lince (výluka) druh nepřepíše; teprve když v několika snímcích za sebou jezdí
 * na lince jen autobusy bez jediného trolejbusu (např. předchozí chyba nebo ojedinělý parciální trolejbus
 * na autobusové lince), zapamatovaný druh se zruší. Naopak ojedinělý trolejbus mezi autobusy na stejné lince
 * se vůbec nenaučí. Ukládá se v zařízení, takže to platí i po restartu, než přijdou první polohy.
 */
object LineKinds {
    private const val PREFS = "line_kinds"
    private const val KEY = "kinds"
    private const val KEY_STREAKS = "bus_streaks"
    private const val KEY_VERSION = "v"
    private const val VERSION = 2
    /** Kolik po sobě jdoucích snímků jen s autobusy (bez vozu jiného druhu) zruší zapamatovaný druh. */
    internal const val UNLEARN_STREAK = 5
    private const val BUS_MODE = "bus"
    private val LEARNABLE = setOf("trolleybus", "tram", "metro", "ferry", "funicular")

    private val kinds = ConcurrentHashMap<String, String>()
    private val busStrikes = ConcurrentHashMap<String, Int>()
    @Volatile private var ctx: Context? = null

    class Batch {
        internal val counts = HashMap<String, HashMap<String, Int>>()

        fun add(agency: String, line: String, mode: String) {
            if (agency.isBlank() || line.isBlank() || line == "?") return
            if (mode != BUS_MODE && mode !in LEARNABLE) return
            val k = key(agency, line)
            val m = counts.getOrPut(k) { HashMap(4) }
            m[mode] = (m[mode] ?: 0) + 1
        }
    }

    @Synchronized
    fun init(context: Context) {
        val c = context.applicationContext
        ctx = c
        kinds.clear()
        busStrikes.clear()
        runCatching {
            val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_VERSION, 1) < VERSION) {
                // Starší verze se mohly natrvalo zaseknout na chybném druhu (např. bus linka 83 jako trolejbus).
                prefs.edit().remove(KEY).remove(KEY_STREAKS).putInt(KEY_VERSION, VERSION).apply()
                return
            }
            prefs.getStringSet(KEY, emptySet())?.forEach { e ->
                val i = e.lastIndexOf('|')
                if (i > 0) kinds[e.substring(0, i)] = e.substring(i + 1)
            }
            prefs.getStringSet(KEY_STREAKS, emptySet())?.forEach { e ->
                val i = e.lastIndexOf('|')
                val n = if (i > 0) e.substring(i + 1).toIntOrNull() else null
                if (n != null && n > 0 && kinds.containsKey(e.substring(0, i))) {
                    busStrikes[e.substring(0, i)] = n
                }
            }
        }
    }

    private fun key(agency: String, line: String) = agency.trim() + "|" + line.trim().uppercase()

    /** Druh linky ze živých dat (trolleybus, tram…), null = nezjištěno (bere se kategorie z jízdního řádu). */
    fun modeOf(agency: String, line: String): String? = if (kinds.isEmpty()) null else kinds[key(agency, line)]

    @Synchronized
    internal fun learn(agency: String, line: String, mode: String) {
        if (agency.isBlank() || line.isBlank() || line == "?") return
        if (mode != BUS_MODE && mode !in LEARNABLE) return
        val k = key(agency, line)
        val changed = applyOne(k, mode)
        if (changed) persist()
    }

    @Synchronized
    internal fun applyBatch(batch: Batch) {
        if (batch.counts.isEmpty()) return
        var changed = false
        for ((k, modeCounts) in batch.counts) {
            if (applyCounts(k, modeCounts)) changed = true
        }
        if (changed) persist()
    }

    private fun applyOne(k: String, mode: String): Boolean {
        if (mode in LEARNABLE) {
            val prev = kinds.put(k, mode)
            val hadStrike = busStrikes.remove(k) != null
            return prev != mode || hadStrike
        }
        if (!kinds.containsKey(k)) return false
        val next = (busStrikes[k] ?: 0) + 1
        if (next >= UNLEARN_STREAK) {
            kinds.remove(k)
            busStrikes.remove(k)
        } else {
            busStrikes[k] = next
        }
        return true
    }

    private fun applyCounts(k: String, modeCounts: Map<String, Int>): Boolean {
        val busCount = modeCounts[BUS_MODE] ?: 0
        val topLearnable = modeCounts.entries
            .filter { it.key in LEARNABLE }
            .maxByOrNull { it.value }
        if (topLearnable != null) {
            val (mode, count) = topLearnable
            val cur = kinds[k]
            if (cur == null) {
                // Ojedinělý vůz jiného druhu na autobusové lince (např. trolejbus mezi autobusy) ji nepřepíše.
                if (count < busCount) return false
                kinds[k] = mode
                busStrikes.remove(k)
                return true
            }
            if (cur == mode) {
                return busStrikes.remove(k) != null
            }
            val curCount = modeCounts[cur] ?: 0
            if (count >= busCount && count > curCount) {
                kinds[k] = mode
                busStrikes.remove(k)
                return true
            }
            return false
        }
        if (busCount > 0 && kinds.containsKey(k)) {
            val next = (busStrikes[k] ?: 0) + 1
            if (next >= UNLEARN_STREAK) {
                kinds.remove(k)
                busStrikes.remove(k)
            } else {
                busStrikes[k] = next
            }
            return true
        }
        return false
    }

    private fun persist() {
        val c = ctx ?: return
        val kindSet = kinds.entries.mapTo(HashSet()) { "${it.key}|${it.value}" }
        val streakSet = busStrikes.entries.mapTo(HashSet()) { "${it.key}|${it.value}" }
        runCatching {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_VERSION, VERSION)
                .putStringSet(KEY, kindSet)
                .putStringSet(KEY_STREAKS, streakSet)
                .apply()
        }
    }

    @Synchronized
    internal fun clearForTest() {
        kinds.clear()
        busStrikes.clear()
    }
}

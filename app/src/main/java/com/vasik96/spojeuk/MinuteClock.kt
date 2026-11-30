package com.vasik96.spojeuk

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * "Teď" pro odpočty "za X min": přepne se přesně se změnou minuty na hodinách (15:55 → 15:56), ne až po
 * pevném intervalu, a po návratu do appky (minimalizace, zamčený telefon) se obnoví hned.
 *
 * Proč ne `while (true) { delay(30 s) }`: delay běží na uptime hodinách, které v hlubokém spánku telefonu stojí,
 * takže po odemčení mohl odpočet zůstat o několik minut pozadu, dokud interval "nedoběhl".
 */
@Composable
internal fun rememberMinuteClock(): State<LocalDateTime> {
    val lifecycleOwner = LocalLifecycleOwner.current
    return produceState(nowPrague(), lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = nowPrague()
                delay(msToNextMinute(value))
            }
        }
    }
}

/** Ms do začátku další minuty na hodinách (+ malá rezerva, aby probuzení nepadlo těsně před přelom). */
internal fun msToNextMinute(now: LocalDateTime): Long =
    ChronoUnit.MILLIS.between(now, now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)) + 30

/**
 * Celé minuty do odjezdu [at] zaokrouhlené nahoru, takže odpovídají rozdílu časů na hodinách
 * (odjezd 16:06, teď 15:55:30 → 11). 0 a méně = odjíždí teď / už odjel.
 */
internal fun minutesUntil(now: LocalDateTime, at: LocalDateTime): Long {
    val secs = ChronoUnit.SECONDS.between(now, at)
    return if (secs > 0) (secs + 59) / 60 else secs / 60
}

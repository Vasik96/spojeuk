package com.vasik96.spojeuk

import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hub pohybu: vůz, který na chvíli vypadl z dat, se objeví rovnou na skutečném místě; po návratu z pozadí rozjetá
 * animace pokračuje a vůz do nové polohy dojede animací (skočí jen daleko nebo mimo záběr). Hodiny řídí test.
 */
class MotionHubTest {

    private var now = 1_000_000L
    private val hub = MotionHub(routes = null, scope = CoroutineScope(Dispatchers.Unconfined), elapsed = { now })

    private fun north(m: Double) = LatLng(50.000 + m / 111_195.0, 14.000)
    private fun meters(p: LatLng?) = (p!!.latitude - 50.000) * 111_195.0

    private fun bus(m: Double) = Vehicle(
        source = "duk", lat = north(m).latitude, lng = north(m).longitude, line = "13", delay = 0,
        observedAtMs = System.currentTimeMillis() + now, id = 451, serverUid = "v451",
    )

    private fun batch(vararg m: Double) = hub.update(m.map { "v451" to bus(it) }, followRoads = false)

    /** Snímky po 33 ms po dobu [ms]; vrací polohu (m na sever) po posledním. */
    private fun frames(ms: Long, view: ViewBox? = null): Double {
        var t = 0L
        while (t < ms) { now += 33; t += 33; hub.tick(now, view) }
        return meters(hub.positionOf("v451"))
    }

    @Test
    fun revivedVehicleAppearsAtItsRealPositionWithoutMotion() {
        batch(0.0)
        frames(2_000)
        hub.update(emptyList(), followRoads = false)   // vypadl z dat (na mapě doznívá a zmizí)
        now += 12_000
        batch(150.0)                                   // vrátil se o 150 m dál
        hub.tick(now)
        assertEquals("objeví se rovnou na skutečném místě", 150.0, meters(hub.positionOf("v451")), 0.5)
        val e = hub.entryOf("v451")!!
        assertEquals("skok nemá rychlost", 0.0, e.velLat, 0.0)
    }

    @Test
    fun shortBackgroundThenNewFixIsAnimated() {
        batch(0.0)
        frames(2_000)
        hub.onStop()
        now += 50_000                                  // na pozadí (mezi dávkami víc než STALE_BATCH_MS)
        hub.onStart()
        batch(150.0)
        val first = frames(33)
        assertTrue("první snímek ještě u staré polohy ($first m)", first < 20.0)
        val end = frames(1_100)
        assertEquals("za 1 s v nové poloze", 150.0, end, 0.5)
    }

    @Test
    fun animationInFlightContinuesAfterResume() {
        batch(0.0)
        frames(500)
        now += 6_000
        batch(200.0)
        val before = frames(300)                       // rozjetá animace
        assertTrue(before in 5.0..195.0)
        hub.onStop()
        now += 8_000                                   // pár sekund na pozadí
        hub.onStart()
        val after = frames(33)
        assertTrue("pokračuje, kde přestala ($before -> $after m), ne skok do cíle", after - before < 40.0)
        assertEquals(200.0, frames(1_000), 0.5)
    }

    @Test
    fun longBackgroundFarMoveJumps() {
        batch(0.0)
        frames(1_000)
        hub.onStop()
        now += 120_000
        hub.onStart()
        batch(1_600.0)                                 // přes 1,5 km: skok
        assertEquals(1_600.0, frames(33), 0.5)
    }

    @Test
    fun longBackgroundOffscreenVehicleJumps() {
        batch(0.0)
        val elsewhere = ViewBox(51.0, 15.0, 51.1, 15.1)
        frames(1_000, elsewhere)
        hub.onStop()
        now += 60_000
        hub.onStart()
        batch(150.0)
        now += 1_000                                   // mimo záběr se posouvá jen jednou za vteřinu
        hub.tick(now, elsewhere)
        assertEquals(150.0, meters(hub.positionOf("v451")), 0.5)
    }

    @Test
    fun mapClosedInForegroundStillSnaps() {
        // bez pozadí: mapa (záložka) byla zavřená a polohy se neobnovovaly => vozy se objevují znovu, skočit
        batch(0.0)
        frames(1_000)
        hub.active = false
        now += 60_000
        hub.active = true
        batch(150.0)
        assertEquals(150.0, frames(33), 0.5)
    }

    @Test
    fun hiddenMapDoesNotQueueAnimations() {
        batch(0.0)
        frames(1_000)
        hub.active = false                             // jiná záložka: snímky mapy stojí, data chodí dál
        for (i in 1..12) { now += 15_000; batch(100.0 * i) }
        hub.active = true
        assertEquals("po návratu na mapu rovnou na skutečné poloze", 1_200.0, frames(33), 0.5)
    }

    @Test
    fun batchWithoutNewFixesDoesNotConsumeLongAbsence() {
        batch(0.0)
        frames(1_000)
        hub.onStop()
        now += 300_000
        hub.onStart()
        batch(0.0)                                     // přepočet staré odpovědi (dotaz selhal): nic nového
        frames(33)
        now += 2_500
        batch(1_600.0)                                 // skutečná nová poloha přes 1,5 km dál: skok, ne přelet
        assertEquals(1_600.0, frames(33), 0.5)
    }

    @Test
    fun standingVehicleOnOpenMapStillAnimatesWhenItDeparts() {
        batch(0.0)
        frames(1_000)
        val obs = hub.entryOf("v451")!!.vehicle
        // stojí na konečné: server minutu drží stejnou polohu i čas (na otevřené mapě, bez pozadí)
        repeat(10) { now += 6_000; hub.update(listOf("v451" to obs), followRoads = false); frames(33) }
        batch(150.0)
        val first = frames(33)
        assertTrue("rozjezd animací, ne skok ($first m)", first < 20.0)
        assertEquals(150.0, frames(1_100), 0.5)
    }

    @Test
    fun moveUpToLimitIsAnimated() {
        batch(0.0)
        frames(1_000)
        now += 60_000                                  // výpadek na otevřené mapě
        batch(1_400.0)
        val first = frames(33)
        assertTrue("animace, ne skok ($first m)", first < 100.0)
        assertEquals(1_400.0, frames(3_100), 0.5)
    }

    @Test
    fun lightTickMovesOnlyVehiclesInView() {
        val inView = ViewBox(49.99, 13.99, 50.01, 14.01)
        batch(0.0)
        frames(1_000, inView)
        now += 6_000
        batch(100.0)
        var t = 0L
        while (t < 500) { now += 33; t += 33; hub.tick(now, inView, offscreen = false) }
        val mid = meters(hub.positionOf("v451"))
        assertTrue("vůz v záběru se při otevírání panelu dál hýbe ($mid m)", mid in 5.0..99.0)
        val e = hub.entryOf("v451")!!
        assertTrue("a má rychlost pro plynulé dopočítání", e.velLat > 0.0)
        // vůz mimo záběr se v levném kroku vůbec neposouvá
        val elsewhere = ViewBox(51.0, 15.0, 51.1, 15.1)
        now += 2_000
        hub.tick(now, elsewhere, offscreen = false)
        assertEquals(mid, meters(hub.positionOf("v451")), 1e-6)
    }
}

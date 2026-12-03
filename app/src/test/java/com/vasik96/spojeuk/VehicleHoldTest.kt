package com.vasik96.spojeuk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleHoldTest {
    private val hold = VehicleHold()
    /** Jiný vůz v odpovědi (prázdná odpověď znamená výpadek serveru a nedrží se). */
    private val other = Vehicle(source = "dpmd", lat = 50.7, lng = 14.2, line = "5", delay = 0, observedAtMs = 0L,
        id = 9, serverUid = "d9")

    private fun v(uid: String, id: Int = 451, source: String = "duk", sources: List<String> = emptyList()) = Vehicle(
        source = source, lat = 50.0, lng = 14.0, line = "13", delay = 0, observedAtMs = 0L, id = id,
        serverUid = uid, sources = sources,
    )

    @Test
    fun missingVehicleIsHeldBriefly() {
        val a = v("v451")
        val b = v("v452", id = 452)
        hold.apply(listOf(a, b), 0L)
        val held = hold.apply(listOf(b), 6_000L)
        assertEquals(listOf("v452", "v451"), held.map { it.uid })
        assertTrue("podržený je tentýž objekt (stejná poloha i čas)", held[1] === a)
        assertEquals(listOf("v452", "v451"), hold.apply(listOf(b), VehicleHold.HOLD_MS).map { it.uid })
        assertEquals("po HOLD_MS zmizí", listOf("v452"), hold.apply(listOf(b), VehicleHold.HOLD_MS + 1_000L).map { it.uid })
    }

    @Test
    fun returningVehicleReplacesHeldCopy() {
        hold.apply(listOf(v("v451")), 0L)
        hold.apply(listOf(other), 6_000L)
        val back = v("v451")
        val out = hold.apply(listOf(back), 12_000L)
        assertTrue("vrácený vůz je ten čerstvý, ne podržená kopie", out.first() === back)
        assertEquals("v451 jen jednou", 1, out.count { it.uid == "v451" })
    }

    @Test
    fun positionBasedUidIsNotHeld() {
        hold.apply(listOf(v("p50.0,14.0", id = 0), other), 0L)
        assertEquals(listOf(other), hold.apply(listOf(other), 6_000L))
    }

    @Test
    fun vehicleOnlyFromDisabledSourceIsNotHeld() {
        hold.apply(listOf(v("v451", sources = listOf("duk")), other), 0L)
        assertEquals(listOf(other), hold.apply(listOf(other), 6_000L, disabled = setOf("duk")))
        hold.apply(listOf(v("v452", id = 452, sources = listOf("dpmul", "duk")), other), 7_000L)
        assertEquals(2, hold.apply(listOf(other), 8_000L, disabled = setOf("duk")).size)
    }

    @Test
    fun sameVehicleUnderNewUidIsNotDuplicated() {
        hold.apply(listOf(v("v451")), 0L)
        val renamed = v("x451")   // stejný zdroj i číslo vozu
        assertEquals(listOf(renamed), hold.apply(listOf(renamed), 6_000L))
        // přejmenovaný pak vypadne: podrží se jen jednou (nový uid), ne starý i nový
        assertEquals(listOf("d9", "x451"), hold.apply(listOf(other), 9_000L).map { it.uid })
    }

    @Test
    fun sameNumberFromOtherSourceIsAnotherVehicle() {
        hold.apply(listOf(v("d834", id = 834, source = "dpmd")), 0L)
        val other = v("v834", id = 834, source = "duk")
        assertEquals(listOf("v834", "d834"), hold.apply(listOf(other), 6_000L).map { it.uid })
    }

    @Test
    fun emptyResponseIsNotHeldAndHoldingFlagTracksState() {
        val a = v("v451")
        hold.apply(listOf(a, v("v452", id = 452)), 0L)
        hold.apply(listOf(a), 6_000L)
        assertTrue(hold.holding)
        assertTrue("server nedostupný (prázdná odpověď): mapa se vyprázdní", hold.apply(emptyList(), 7_000L).isEmpty())
        assertTrue(!hold.holding)
    }

    @Test
    fun sameTripFromOtherSourceIsNotDuplicated() {
        val dpmul = Vehicle(source = "dpmul", lat = 50.0, lng = 14.0, line = "13", delay = 0, observedAtMs = 0L,
            id = 451, serverUid = "v451", tid = 77)
        hold.apply(listOf(dpmul), 0L)
        val duk = Vehicle(source = "duk", lat = 50.0007, lng = 14.0, line = "13", delay = 0, observedAtMs = 0L,
            serverUid = "p50.0007,14.0", tid = 77)
        assertEquals(listOf(duk), hold.apply(listOf(duk), 6_000L))
    }
}

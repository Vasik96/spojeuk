package com.vasik96.spojeuk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Varianty vlaků (číslo + 100 000…) dostanou linku původního vlaku, stejně jako train-line.js na webu. */
class TrainVariantsTest {
    private val lines = mapOf("1322" to "R14", "941" to "R10", "6031" to "S31", "7759" to "Os 7759", "1060" to "R14 (NAD)")
    private val lookup: (String) -> String? = { lines[it] }

    @Test fun baseNumber() {
        assertEquals("1322", TrainVariants.baseTrainNo("101322"))
        assertEquals("1322", TrainVariants.baseTrainNo("0201322"))
        assertEquals("941", TrainVariants.baseTrainNo("300941"))
        assertNull(TrainVariants.baseTrainNo("99999"))
        assertNull(TrainVariants.baseTrainNo("100000"))
    }

    @Test fun rawVsLine() {
        for (l in listOf("Os 6805", "R 300941 (NAD)", "EC 100296", "", "?")) assertTrue(l, TrainVariants.isRaw(l))
        for (l in listOf("R14", "S1", "U5", "R14 (NAD)", "RE20", "L4")) assertFalse(l, TrainVariants.isRaw(l))
    }

    @Test fun variantGetsBaseLine() {
        assertEquals("R14", TrainVariants.resolve("R 101322", "101322", lookup))
        assertEquals("R10 (NAD)", TrainVariants.resolve("R 300941 (NAD)", "300941", lookup))
        assertEquals("S31", TrainVariants.resolve("Os 106031", "106031", lookup))
        assertEquals("R14", TrainVariants.resolve("Os 101060", "101060", lookup))
        // vlastní linka má přednost, bez linky u původního čísla zůstane surové označení
        assertEquals("L4", TrainVariants.resolve("L4", "116001") { "R22" })
        assertEquals("Os 107759", TrainVariants.resolve("Os 107759", "107759", lookup))
        assertEquals("Os 6805", TrainVariants.resolve("Os 6805", "6805", lookup))
    }

    @Test fun lineForLiveNumber() {
        assertEquals("R14", TrainVariants.lineFor("101322", lookup))   // varianta v jízdním řádu není
        assertEquals("R14", TrainVariants.lineFor("1322", lookup))
        assertEquals("Os 7759", TrainVariants.lineFor("7759", lookup))
        assertNull(TrainVariants.lineFor("555555", lookup))
        assertNull(TrainVariants.lineFor("", lookup))
    }
}

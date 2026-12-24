package app.calwidget

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SportMathTest {
    @Test fun formats() {
        assertEquals("5,2", SportMath.km(5200.0))
        assertEquals("28:14", SportMath.duration(1694))
        assertEquals("1h32", SportMath.duration(5520))
        assertEquals("5:25", SportMath.pace(5200.0, 1694))
        assertEquals("30,0", SportMath.speed(30_000.0, 3600))
    }

    @Test fun maxHr() {
        assertEquals(190.0, SportMath.maxHr(emptyList()), 0.0)
        assertEquals(190.0, SportMath.maxHr(listOf(120, 150)), 0.0)
        assertEquals(185.0, SportMath.maxHr(listOf(120, 185, 170)), 0.0)
    }

    @Test fun loadSplit() {
        // max 200: 100 bpm (50 %) for 2 min → low ×1, 170 (85 %) for 1 min → high ×4, 190 (95 %) for 1 min → anaerobic ×5
        val samples = listOf(0L to 100L, 60L to 100L, 120L to 170L, 180L to 190L, 240L to 190L)
        assertArrayEquals(doubleArrayOf(2.0, 4.0, 5.0), SportMath.loadSplit(samples, 200.0), 1e-9)
        // a 10-minute pause counts as one minute; the last sample opens no interval
        assertArrayEquals(doubleArrayOf(1.0, 0.0, 0.0), SportMath.loadSplit(listOf(0L to 100L, 600L to 100L), 200.0), 1e-9)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0), SportMath.loadSplit(emptyList(), 200.0), 1e-9)
    }

    @Test fun focus() {
        assertEquals("Pas assez de données", SportMath.focus(doubleArrayOf(0.0, 0.0, 0.0)))
        // the Garmin screenshot's split: 1255 low, 1143 high, 65 anaerobic
        assertEquals("Manque d'anaérobie", SportMath.focus(doubleArrayOf(1255.0, 1143.0, 65.0)))
        assertEquals("Manque d'aérobie haute", SportMath.focus(doubleArrayOf(700.0, 100.0, 200.0)))
        assertEquals("Manque d'aérobie basse", SportMath.focus(doubleArrayOf(200.0, 500.0, 300.0)))
        assertEquals("Équilibrée", SportMath.focus(doubleArrayOf(500.0, 300.0, 200.0)))
    }

    @Test fun emoji() {
        assertEquals("👟", SportMath.emoji("Run"))
        assertEquals("💪", SportMath.emoji("Unknown"))
    }
}

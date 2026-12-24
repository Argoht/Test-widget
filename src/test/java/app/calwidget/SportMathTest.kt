package app.calwidget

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

    @Test fun buckets() {
        assertEquals(0, SportMath.bucket(130.0, 152.0, 171.0))
        assertEquals(1, SportMath.bucket(160.0, 152.0, 171.0))
        assertEquals(2, SportMath.bucket(171.0, 152.0, 171.0))
    }

    @Test fun focus() {
        assertEquals("Pas assez de données", SportMath.focus(doubleArrayOf(0.0, 0.0, 0.0)))
        // the Garmin screenshot's split: 1255 low, 1143 high, 65 anaerobic
        assertEquals("Manque d'anaérobie", SportMath.focus(doubleArrayOf(1255.0, 1143.0, 65.0)))
        assertEquals("Manque d'aérobie haute", SportMath.focus(doubleArrayOf(700.0, 100.0, 200.0)))
        assertEquals("Manque d'aérobie basse", SportMath.focus(doubleArrayOf(200.0, 500.0, 300.0)))
        assertEquals("Équilibrée", SportMath.focus(doubleArrayOf(500.0, 300.0, 200.0)))
    }
}

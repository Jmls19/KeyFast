package br.com.rotafacil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalWindowTest {
    @Test
    fun arrivalBeforeWindowWaitsUntilStartAndIsPunctual() {
        val result = evaluateArrivalWindow(10 * 60.0 + 30, 11 * 60.0, 12 * 60.0 + 45)
        assertEquals(30.0, result.waitingMinutes, 0.001)
        assertEquals(11 * 60.0, result.effectiveArrivalMinute, 0.001)
        assertEquals(0.0, result.latenessMinutes, 0.001)
    }

    @Test
    fun arrivalInsideWindowIsPunctual() {
        val result = evaluateArrivalWindow(12 * 60.0, 11 * 60.0, 12 * 60.0 + 45)
        assertEquals(0.0, result.waitingMinutes, 0.001)
        assertEquals(0.0, result.latenessMinutes, 0.001)
    }

    @Test
    fun arrivalExactlyAtWindowEndIsPunctual() {
        val result = evaluateArrivalWindow(12 * 60.0 + 45, 11 * 60.0, 12 * 60.0 + 45)
        assertEquals(0.0, result.latenessMinutes, 0.001)
    }

    @Test
    fun arrivalOneMinuteAfterWindowEndIsLate() {
        val result = evaluateArrivalWindow(12 * 60.0 + 46, 11 * 60.0, 12 * 60.0 + 45)
        assertEquals(1.0, result.latenessMinutes, 0.001)
        assertTrue(result.waitingMinutes == 0.0)
    }
}

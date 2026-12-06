package br.com.rotafacil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteObjectiveTest {
    @Test
    fun punctualPlanWinsOverLatePlanEvenWhenLonger() {
        val punctual = routeObjectiveCost(0, 0.0, 300.0)
        val late = routeObjectiveCost(1, 1.0, 30.0)
        assertTrue(punctual < late)
    }

    @Test
    fun fewerLateMinutesWinsWhenLateStopCountIsEqual() {
        val smallDelay = routeObjectiveCost(1, 1.0, 300.0)
        val largeDelay = routeObjectiveCost(1, 5.0, 30.0)
        assertTrue(smallDelay < largeDelay)
    }

    @Test
    fun elapsedTimeBreaksTieAfterCommitmentsAndLateness() {
        val shorter = routeObjectiveCost(0, 0.0, 100.0)
        val longer = routeObjectiveCost(0, 0.0, 120.0)
        assertEquals(20.0, longer - shorter, 0.001)
    }
}

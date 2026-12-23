package br.com.rotafacil

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TerritorialCoveragePlannerTest {
    @Test fun groupsStopsUsingRoadReachabilityRatherThanStraightLineDistance() {
        // Origin + three stops. Stops 0 and 1 (matrix indices 1 and 2)
        // are connected by a short road; stop 2 is separated by a long detour.
        val distances = arrayOf(
            doubleArrayOf(0.0, 100.0, 200.0, 900.0),
            doubleArrayOf(100.0, 0.0, 180.0, 1100.0),
            doubleArrayOf(200.0, 180.0, 0.0, 950.0),
            doubleArrayOf(900.0, 1100.0, 950.0, 0.0)
        )
        val durations = arrayOf(
            doubleArrayOf(0.0, 20.0, 35.0, 180.0),
            doubleArrayOf(20.0, 0.0, 30.0, 210.0),
            doubleArrayOf(35.0, 30.0, 0.0, 190.0),
            doubleArrayOf(180.0, 210.0, 190.0, 0.0)
        )

        val result = TerritorialCoveragePlanner.buildSectors(3, distances, durations)

        assertEquals(2, result.sectorCount)
        assertEquals(result.sectorByStop[0], result.sectorByStop[1])
        assertEquals(false, result.sectorByStop[0] == result.sectorByStop[2])
    }

    @Test fun respectsDirectedRoadReachabilityAndAllowsOneWayConnection() {
        val unreachable = Double.POSITIVE_INFINITY
        val distances = arrayOf(
            doubleArrayOf(0.0, 100.0, 100.0),
            doubleArrayOf(100.0, 0.0, 700.0),
            doubleArrayOf(100.0, unreachable, 0.0)
        )
        val durations = arrayOf(
            doubleArrayOf(0.0, 20.0, 20.0),
            doubleArrayOf(20.0, 0.0, 90.0),
            doubleArrayOf(20.0, unreachable, 0.0)
        )

        val result = TerritorialCoveragePlanner.buildSectors(2, distances, durations)

        assertEquals(1, result.sectorCount)
        assertArrayEquals(intArrayOf(0, 0), result.sectorByStop)
    }

    @Test fun findsNearestReachableStopFromOriginMatrixRow() {
        val result = TerritorialCoveragePlanner.nearestReachableStop(
            doubleArrayOf(0.0, 450.0, 120.0, Double.POSITIVE_INFINITY), 3
        )
        assertEquals(1, result)
    }
}

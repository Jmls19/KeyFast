package br.com.rotafacil

import org.junit.Assert.assertEquals
import org.junit.Test

class JourneyDistanceTest {
    @Test fun calculatesContinuousGpsPath() {
        val samples = listOf(
            JourneyGpsSample(-22.0, -42.0, 5.0, 1000L),
            JourneyGpsSample(-22.0, -41.999, 5.0, 11000L),
            JourneyGpsSample(-22.0, -41.998, 5.0, 21000L)
        )
        val meters = JourneyDistance.calculateMeters(samples)
        assertEquals(true, meters in 190.0..230.0)
    }

    @Test fun ignoresImpreciseSamplesAndImpossibleJumps() {
        val samples = listOf(
            JourneyGpsSample(-22.0, -42.0, 5.0, 1000L),
            JourneyGpsSample(-22.0, -41.9, 5.0, 2000L),
            JourneyGpsSample(-22.0, -41.899, 150.0, 12000L)
        )
        assertEquals(0.0, JourneyDistance.calculateMeters(samples), 0.01)
    }

    @Test fun ignoresStationaryGpsNoise() {
        val samples = listOf(
            JourneyGpsSample(-22.0, -42.0, 8.0, 1000L),
            JourneyGpsSample(-22.00001, -42.0, 8.0, 11000L)
        )
        assertEquals(0.0, JourneyDistance.calculateMeters(samples), 0.01)
    }
}

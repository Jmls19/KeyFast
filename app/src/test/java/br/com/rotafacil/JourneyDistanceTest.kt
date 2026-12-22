package br.com.rotafacil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JourneyDistanceTest {
    @Test fun calculatesContinuousGpsPath() {
        val samples = listOf(
            JourneyGpsSample(-22.0, -42.0, 5.0, 1000L),
            JourneyGpsSample(-22.0, -41.999, 5.0, 11000L),
            JourneyGpsSample(-22.0, -41.998, 5.0, 21000L)
        )
        val result = JourneyDistance.analyze(samples)
        assertTrue(result.distanceMeters in 190.0..230.0)
        assertEquals(1, result.segments.size)
        assertEquals(3, result.segments.single().size)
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

    @Test fun accumulatesSmallMovementUntilItExceedsGpsUncertainty() {
        val samples = listOf(
            JourneyGpsSample(-22.0, -42.0, 5.0, 1000L),
            JourneyGpsSample(-21.99999, -42.0, 5.0, 3500L),
            JourneyGpsSample(-21.99998, -42.0, 5.0, 6000L),
            JourneyGpsSample(-21.99980, -42.0, 5.0, 8500L)
        )
        assertTrue(JourneyDistance.calculateMeters(samples) > 20.0)
    }

    @Test fun startsANewTrackSegmentAfterLongGpsGap() {
        val samples = listOf(
            JourneyGpsSample(-22.0, -42.0, 5.0, 1000L),
            JourneyGpsSample(-22.0, -41.999, 5.0, 11000L),
            JourneyGpsSample(-22.0, -41.998, 5.0, 131000L),
            JourneyGpsSample(-22.0, -41.997, 5.0, 141000L)
        )
        val result = JourneyDistance.analyze(samples)
        assertEquals(2, result.segments.size)
        assertTrue(result.distanceMeters in 190.0..230.0)
    }
}

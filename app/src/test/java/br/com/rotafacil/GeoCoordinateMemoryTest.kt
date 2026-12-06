package br.com.rotafacil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeoCoordinateMemoryTest {
    @Test
    fun prefersMoreAccurateSamplesWhenLocationsAgree() {
        val result = estimateStoredCoordinate(listOf(
            GeoCoordinateSample(-22.28, -42.53, 40.0),
            GeoCoordinateSample(-22.2801, -42.5301, 5.0)
        ))
        requireNotNull(result)
        assertEquals(-22.2801, result.first, 0.00001)
        assertEquals(-42.5301, result.second, 0.00001)
    }

    @Test
    fun avoidsAveragingGeographicallyDistantObservations() {
        val result = estimateStoredCoordinate(listOf(
            GeoCoordinateSample(-22.28, -42.53, 5.0),
            GeoCoordinateSample(-22.30, -42.55, 40.0)
        ))
        requireNotNull(result)
        assertEquals(-22.28, result.first, 0.000001)
        assertEquals(-42.53, result.second, 0.000001)
    }

    @Test
    fun rejectsInvalidOrInaccurateSamples() {
        assertNull(estimateStoredCoordinate(listOf(
            GeoCoordinateSample(91.0, 0.0, 5.0),
            GeoCoordinateSample(-22.0, -42.0, 80.0)
        )))
    }
}

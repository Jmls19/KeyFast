package br.com.rotafacil

import kotlin.math.*

data class JourneyGpsSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double,
    val timeMillis: Long
)

object JourneyDistance {
    private const val EARTH_RADIUS_METERS = 6371000.0

    fun calculateMeters(samples: List<JourneyGpsSample>): Double {
        val valid = samples.filter {
            it.latitude.isFinite() && it.longitude.isFinite() &&
                it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
                it.accuracyMeters.isFinite() && it.accuracyMeters in 0.1..100.0 &&
                it.timeMillis > 0L
        }.sortedBy { it.timeMillis }

        var total = 0.0
        var previous: JourneyGpsSample? = null
        for (sample in valid) {
            val before = previous
            if (before == null) {
                previous = sample
                continue
            }
            val elapsed = sample.timeMillis - before.timeMillis
            if (elapsed <= 0L || elapsed > 5 * 60 * 1000L) {
                previous = sample
                continue
            }
            val segment = haversineMeters(before.latitude, before.longitude, sample.latitude, sample.longitude)
            val speed = segment / (elapsed / 1000.0)
            val noiseFloor = max(8.0, (before.accuracyMeters + sample.accuracyMeters) * 0.35)
            if (speed <= 45.0 && segment > noiseFloor) total += segment
            previous = sample
        }
        return total
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0)
        return 2.0 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

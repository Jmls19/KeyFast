package br.com.rotafacil

import kotlin.math.*

data class JourneyGpsSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double,
    val timeMillis: Long
)

data class JourneyDistanceResult(
    val distanceMeters: Double,
    val segments: List<List<JourneyGpsSample>>
)

object JourneyDistance {
    private const val EARTH_RADIUS_METERS = 6371000.0
    private const val MAX_ACCURACY_METERS = 100.0
    private const val MAX_GAP_MILLIS = 90_000L
    private const val MAX_SPEED_METERS_PER_SECOND = 45.0

    /**
     * Reconstitui o rastro GPS em segmentos. Lacunas longas e saltos impossíveis
     * encerram um segmento para não desenhar uma linha reta que o veículo não percorreu.
     * Pequenos ruídos ficam acumulados até haver deslocamento acima da incerteza do GPS.
     */
    fun analyze(samples: List<JourneyGpsSample>): JourneyDistanceResult {
        val valid = samples.filter {
            it.latitude.isFinite() && it.longitude.isFinite() &&
                it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
                it.accuracyMeters.isFinite() && it.accuracyMeters in 0.1..MAX_ACCURACY_METERS &&
                it.timeMillis > 0L
        }.sortedBy { it.timeMillis }

        var total = 0.0
        var anchor: JourneyGpsSample? = null
        var currentSegment = mutableListOf<JourneyGpsSample>()
        val segments = mutableListOf<List<JourneyGpsSample>>()

        fun finishSegment() {
            if (currentSegment.size >= 2) segments.add(currentSegment.toList())
            currentSegment = mutableListOf()
        }

        for (sample in valid) {
            val before = anchor
            if (before == null) {
                anchor = sample
                continue
            }

            val elapsed = sample.timeMillis - before.timeMillis
            if (elapsed <= 0L) continue
            if (elapsed > MAX_GAP_MILLIS) {
                finishSegment()
                anchor = sample
                continue
            }

            val segmentMeters = haversineMeters(
                before.latitude, before.longitude, sample.latitude, sample.longitude
            )
            val noiseFloor = max(8.0, (before.accuracyMeters + sample.accuracyMeters) * 0.20)
            if (segmentMeters <= noiseFloor) continue

            val speed = segmentMeters / (elapsed / 1000.0)
            if (!speed.isFinite() || speed > MAX_SPEED_METERS_PER_SECOND) {
                finishSegment()
                anchor = sample
                continue
            }

            if (currentSegment.isEmpty()) currentSegment.add(before)
            currentSegment.add(sample)
            total += segmentMeters
            anchor = sample
        }

        finishSegment()
        return JourneyDistanceResult(total, segments)
    }

    fun calculateMeters(samples: List<JourneyGpsSample>): Double = analyze(samples).distanceMeters

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0)
        return 2.0 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

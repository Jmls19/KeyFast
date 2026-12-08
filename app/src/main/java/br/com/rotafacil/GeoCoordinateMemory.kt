package br.com.rotafacil

import kotlin.math.*

internal data class GeoCoordinateSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double
)

/**
 * Combines repeated GPS confirmations while preventing distant samples for
 * an ambiguous address from being averaged into a false midpoint.
 */
internal fun estimateStoredCoordinate(samples: List<GeoCoordinateSample>): Pair<Double, Double>? {
    val valid = samples.filter {
        it.latitude.isFinite() && it.longitude.isFinite() &&
            it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
            it.accuracyMeters.isFinite() && it.accuracyMeters in 0.0..50.0
    }
    if (valid.isEmpty()) return null

    fun weight(sample: GeoCoordinateSample): Double {
        val accuracy = sample.accuracyMeters.coerceAtLeast(5.0)
        return 1.0 / (accuracy * accuracy)
    }

    val weights = valid.map(::weight)
    val totalWeight = weights.sum()
    if (totalWeight <= 0.0 || !totalWeight.isFinite()) return null

    val latitude = valid.indices.sumOf { valid[it].latitude * weights[it] } / totalWeight
    val longitude = valid.indices.sumOf { valid[it].longitude * weights[it] } / totalWeight

    fun metersFromCenter(sample: GeoCoordinateSample): Double {
        val lat1 = Math.toRadians(latitude)
        val lat2 = Math.toRadians(sample.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(sample.longitude - longitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 6371000.0 * 2.0 * atan2(sqrt(h), sqrt(1.0 - h))
    }

    // If the same normalized address points to geographically separate places,
    // prefer the most accurate observation instead of inventing a midpoint.
    if (valid.size > 1 && valid.any { metersFromCenter(it) > 100.0 }) {
        val best = valid.minByOrNull { it.accuracyMeters } ?: return null
        return best.latitude to best.longitude
    }
    return latitude to longitude
}

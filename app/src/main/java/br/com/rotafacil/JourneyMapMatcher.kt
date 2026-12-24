package br.com.rotafacil

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.min

data class JourneyMapMatchResult(
    val distanceMeters: Double,
    val segments: List<List<Pair<Double, Double>>>,
    val matchedSampleCount: Int
)

/**
 * Ajusta pontos GPS à malha viária usando o mesmo serviço OSRM já utilizado
 * pelo planejador. Em caso de baixa confiança, mantém-se o percurso GPS original.
 */
object JourneyMapMatcher {
    private const val MATCH_URL = "https://router.project-osrm.org/match/v1/driving/"
    private const val MAX_POINTS_PER_REQUEST = 80
    private const val MIN_CONFIDENCE = 0.55
    private const val MIN_MATCH_RATIO = 0.75

    fun match(samples: List<JourneyGpsSample>): JourneyMapMatchResult? {
        val valid = samples.filter {
            it.latitude.isFinite() && it.longitude.isFinite() &&
                it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
                it.accuracyMeters.isFinite() && it.accuracyMeters in 0.1..100.0 &&
                it.timeMillis > 0L
        }.sortedBy { it.timeMillis }
        if (valid.size < 2) return null

        val outputSegments = mutableListOf<List<Pair<Double, Double>>>()
        var totalDistance = 0.0
        var matchedSamples = 0
        var start = 0

        while (start < valid.size - 1) {
            val end = min(start + MAX_POINTS_PER_REQUEST, valid.size)
            val chunk = valid.subList(start, end)
            val matched = matchChunk(chunk) ?: return null
            totalDistance += matched.first
            matchedSamples += matched.second
            matched.third.forEach { geometry ->
                if (geometry.size < 2) return@forEach
                val previous = outputSegments.lastOrNull()
                val merged = if (previous != null && previous.last() == geometry.first()) {
                    previous + geometry.drop(1)
                } else {
                    geometry
                }
                outputSegments.add(merged)
            }
            if (end >= valid.size) break
            // Um ponto de sobreposição mantém a continuidade entre requisições
            // sem contar duas vezes a distância na fronteira dos blocos.
            start = end - 1
        }

        if (matchedSamples < (valid.size * MIN_MATCH_RATIO).toInt().coerceAtLeast(2)) return null
        if (!totalDistance.isFinite() || totalDistance <= 0.0 || outputSegments.isEmpty()) return null
        return JourneyMapMatchResult(totalDistance, outputSegments, matchedSamples)
    }

    private fun matchChunk(
        samples: List<JourneyGpsSample>
    ): Triple<Double, Int, List<List<Pair<Double, Double>>>>? {
        if (samples.size < 2) return null
        val coordinates = samples.joinToString(";") { "${it.longitude},${it.latitude}" }
        val radiuses = samples.joinToString(";") { it.accuracyMeters.coerceIn(5.0, 100.0).toInt().toString() }
        val timestamps = samples.joinToString(";") { (it.timeMillis / 1000L).toString() }
        val url = URL(
            MATCH_URL + coordinates +
                "?overview=full&geometries=geojson&steps=false&tidy=true" +
                "&radiuses=" + radiuses + "&timestamps=" + timestamps
        )

        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 20000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "RotaFacil-Android")
        }
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val response = JSONObject(body)
            if (response.optString("code") != "Ok") return null

            val tracepoints = response.optJSONArray("tracepoints") ?: return null
            var matchedCount = 0
            for (index in 0 until tracepoints.length()) {
                if (!tracepoints.isNull(index)) matchedCount++
            }
            if (matchedCount < (samples.size * MIN_MATCH_RATIO).toInt().coerceAtLeast(2)) return null

            val matchings = response.optJSONArray("matchings") ?: return null
            if (matchings.length() == 0) return null
            var distance = 0.0
            val geometries = mutableListOf<List<Pair<Double, Double>>>()
            for (index in 0 until matchings.length()) {
                val matching = matchings.optJSONObject(index) ?: return null
                val confidence = matching.optDouble("confidence", 0.0)
                if (!confidence.isFinite() || confidence < MIN_CONFIDENCE) return null
                val matchedDistance = matching.optDouble("distance", Double.NaN)
                if (!matchedDistance.isFinite() || matchedDistance < 0.0) return null
                distance += matchedDistance

                val geometry = matching.optJSONObject("geometry") ?: return null
                val coordinatesArray = geometry.optJSONArray("coordinates") ?: return null
                val points = (0 until coordinatesArray.length()).mapNotNull { pointIndex ->
                    val pair = coordinatesArray.optJSONArray(pointIndex) ?: return@mapNotNull null
                    if (pair.length() < 2) return@mapNotNull null
                    val lon = pair.optDouble(0, Double.NaN)
                    val lat = pair.optDouble(1, Double.NaN)
                    if (lat.isFinite() && lon.isFinite() &&
                        lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
                }
                if (points.size < 2) return null
                geometries.add(points)
            }
            Triple(distance, matchedCount, geometries)
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }
}

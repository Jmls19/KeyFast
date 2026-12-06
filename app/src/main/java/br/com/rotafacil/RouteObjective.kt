package br.com.rotafacil

/**
 * Lexicographic route objective expressed as a scalar:
 * first minimize the number of late daily commitments, then total lateness,
 * and only then total elapsed time (travel + waiting + service).
 */
internal fun routeObjectiveCost(
    lateStops: Int,
    latenessMinutes: Double,
    elapsedMinutes: Double
): Double {
    if (!latenessMinutes.isFinite() || !elapsedMinutes.isFinite()) return Double.POSITIVE_INFINITY
    return lateStops.coerceAtLeast(0) * 1_000_000.0 +
        latenessMinutes.coerceAtLeast(0.0) * 10_000.0 +
        elapsedMinutes.coerceAtLeast(0.0)
}

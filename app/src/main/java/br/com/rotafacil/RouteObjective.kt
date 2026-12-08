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


/**
 * Penaliza o reaproveitamento de segmentos viários no mesmo percurso.
 * O cumprimento das janelas dos pontos diários continua sendo prioridade
 * absoluta; depois disso, evitar retornar por ruas já percorridas vale
 * mais do que pequenas economias de tempo.
 */
internal const val ROAD_REUSE_PENALTY_LEVEL = 5

internal fun routeRoadReusePenalty(
    repeatedSegments: Int,
    prematureAnchorPassages: Int
): Double {
    // Nível 5/5: cada segmento viário repetido recebe penalidade máxima.
    // A prioridade das janelas dos pontos diários continua definida antes
    // desta penalização, em routeObjectiveCost.
    return repeatedSegments.coerceAtLeast(0) * ROAD_REUSE_PENALTY_LEVEL * 1_000.0 +
        prematureAnchorPassages.coerceAtLeast(0) * 500.0
}

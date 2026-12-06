package br.com.rotafacil

/**
 * Applies a daily stop's arrival window.
 * Arrivals before the window wait until its start; arrivals after its end are late.
 * Service time is intentionally handled by the caller, after arrival evaluation.
 */
internal data class ArrivalWindowResult(
    val effectiveArrivalMinute: Double,
    val waitingMinutes: Double,
    val latenessMinutes: Double
)

internal fun evaluateArrivalWindow(
    arrivalMinute: Double,
    windowStartMinute: Double,
    windowEndMinute: Double
): ArrivalWindowResult {
    val waiting = (windowStartMinute - arrivalMinute).coerceAtLeast(0.0)
    val effectiveArrival = arrivalMinute + waiting
    val lateness = (effectiveArrival - windowEndMinute).coerceAtLeast(0.0)
    return ArrivalWindowResult(effectiveArrival, waiting, lateness)
}

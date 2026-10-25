package com.runner.academy.util

import com.runner.academy.data.PauseInterval
import com.runner.academy.data.TrackPoint

/** The average step length of a track ([TrackPoint.stepM]), shown with the cadence in the details. */
object TrackStepLength {

    /** Less moving time with a step length than this gives no average. */
    private const val MIN_MOVING_MS = 60_000L

    /**
     * Metres per step: each pair's later step length over the pair's moving time (its time minus
     * its overlap with [pauses]); pairs where either point has none are skipped. Null under a
     * minute of such time (no sensor, an old track).
     */
    fun average(points: List<TrackPoint>, pauses: List<PauseInterval>?): Float? {
        var weighted = 0.0
        var movingMs = 0L
        for (i in 1 until points.size) {
            val p = points[i - 1]
            val q = points[i]
            if (p.stepM == null) continue
            val step = q.stepM?.takeIf { it.isFinite() && it > 0f } ?: continue
            val spanMs = q.timestamp - p.timestamp
            val pairMovingMs = (spanMs - TrackPauses.overlapMs(pauses, p.timestamp, q.timestamp)).coerceAtLeast(0L)
            weighted += step.toDouble() * pairMovingMs
            movingMs += pairMovingMs
        }
        if (movingMs < MIN_MOVING_MS) return null
        return (weighted / movingMs).toFloat()
    }
}

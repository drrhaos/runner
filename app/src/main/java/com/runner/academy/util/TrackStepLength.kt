package com.runner.academy.util

import com.runner.academy.data.PauseInterval
import com.runner.academy.data.TrackPoint

/** The average step length of a track ([TrackPoint.stepM]), shown with the cadence in the details. */
object TrackStepLength {

    /** Less moving time with a step length than this gives no average. */
    private const val MIN_MOVING_MS = 60_000L

    /**
     * Metres per step over moving time ([TrackPauses.movingAverage]); null under a minute of it
     * (no sensor, an old track).
     */
    fun average(points: List<TrackPoint>, pauses: List<PauseInterval>?): Float? =
        TrackPauses.movingAverage(points, pauses, MIN_MOVING_MS) { it.stepM }
}

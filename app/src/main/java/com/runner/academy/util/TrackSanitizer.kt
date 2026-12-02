package com.runner.academy.util

import android.location.Location
import com.runner.academy.data.TrackPoint
import com.runner.academy.data.WorkoutType
import com.runner.academy.data.knownAltitude

/**
 * Save-time pipeline: turns the raw points of a finished session into the track that is
 * stored in the database (outliers dropped, near-duplicates merged, GPS gaps flagged), with the
 * same per-run [TrackFilter] the live path uses.
 *
 * Steps, cadence and the foot pod's distance come from the raw points; with the run's
 * [StepDistanceEstimator] and pod factor (the same frozen ones the live path used) dropped
 * stretches are bridged exactly as live.
 *
 * Shared by [com.runner.academy.ui.tracking.WorkoutTrackingViewModel] and the GPS replay tests.
 */
object TrackSanitizer {

    /**
     * @param tailMeters Step distance counted live after the last fix that no fix closed
     *   ([com.runner.academy.data.WorkoutSession.openStepMeters]); stored as the track's tail
     *   ([TrackPoint.tailMeters]). A tail already on [rawPoints] (a stored track) is kept.
     */
    fun sanitize(
        rawPoints: List<TrackPoint>,
        workoutType: WorkoutType,
        stepDistance: StepDistanceEstimator? = null,
        tailMeters: Float = 0f,
        podFactor: Double? = null
    ): List<TrackPoint> {
        if (rawPoints.isEmpty()) return emptyList()
        val result = mutableListOf<TrackPoint>()
        val filter = TrackFilter(workoutType, stepDistance, podFactor)
        // A dropped fix's RR intervals go into the next kept point
        val rr = RrIntervals.Carry()

        for (point in rawPoints) {
            if (point.afterPause == true) filter.onResume()
            val verdict = filter.process(
                toLocation(point),
                forceGapResume = point.afterGap,
                steps = point.steps,
                cadence = point.cadence,
                podM = point.podM
            )
            if (verdict is TrackFilter.Verdict.Rejected && verdict.retractStart) {
                result.forEach(rr::drop)
                result.clear()
            }
            if (verdict !is TrackFilter.Verdict.Accepted) {
                rr.drop(point)
                continue
            }
            // The tail belongs to the last point only
            val kept = verdict.toTrackPoint(point, firstPoint = result.isEmpty()).copy(tailMeters = null, afterPause = null)
            result.add(rr.into(kept))
        }
        rr.closeInto(result)
        val tail = maxOf(tailMeters, rawPoints.last().tailMeters ?: 0f, filter.pendingMeters)
        if (tail > 0f && result.isNotEmpty()) result[result.lastIndex] = result.last().copy(tailMeters = tail)
        return result
    }

    fun toLocation(point: TrackPoint): Location {
        return Location("track").apply {
            latitude = point.latitude
            longitude = point.longitude
            time = if (point.timestamp > 0) point.timestamp else System.currentTimeMillis()
            accuracy = point.accuracy ?: 50f
            speed = point.speed ?: 0f
            // No altitude (or the old 0.0 for none): hasAltitude() stays false, the point keeps none
            point.knownAltitude()?.let { altitude = it }
        }
    }
}

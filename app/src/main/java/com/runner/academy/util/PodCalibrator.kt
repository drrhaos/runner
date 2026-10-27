package com.runner.academy.util

import com.runner.academy.sensor.PodCalibration

/**
 * One run's foot-pod calibration: the [factor] for the pod's speed (live pace, bridges) and the
 * good-GPS observations that update the stored [PodCalibration].
 *
 * - Stretches are taken like [StrideLearner]'s: accepted, ordinary fixes with a reliable signal
 *   and pod data are summed; one of at least [MIN_STRETCH_MS] and [MIN_STRETCH_M] whose
 *   GPS / pod ratio is in [PLAUSIBLE_FACTOR] counts, then a new one begins. A gap, a bridge, an
 *   unreliable fix or one without pod data ([reset] on pause) restarts it.
 * - The factor is frozen for the run, except the first calibration: with none stored, it is
 *   applied as soon as [MIN_RUN_DISTANCE_M] of good GPS is counted ([approximate] turns false)
 *   and handed to [onFirst] to keep at once.
 * - At save, [result] merges what was counted (since the first calibration, if any) into the
 *   stored one, weighted by distance, the weight capped at [MAX_WEIGHT_M] so old runs fade.
 * - A manual factor is never changed.
 *
 * Not thread-safe: use it on the thread that processes fixes.
 */
class PodCalibrator(
    stored: PodCalibration?,
    private val onFirst: (PodCalibration) -> Unit = {}
) {
    private val storedAtStart: PodCalibration? = stored
    private var calibration: PodCalibration? = stored

    /** Multiplies the pod's speed for this run. */
    var factor: Double = stored?.factor ?: 1.0
        private set

    /** True until the pod has a calibration: its pace is an estimate (shown with ≈). */
    val approximate: Boolean get() = calibration == null

    private var stretchStartMs: Long? = null
    private var stretchGpsM = 0.0
    private var stretchPodM = 0.0

    /** Good-GPS distance counted for the stored calibration, and the pod's over the same stretches. */
    private var runGpsM = 0.0
    private var runPodM = 0.0

    /**
     * An accepted fix: [segmentMeters] by GPS since the previous one, [podMeters] by the pod's raw
     * speed over the same time (null without pod data).
     */
    fun onAccepted(
        segmentMeters: Float,
        podMeters: Double?,
        afterGap: Boolean,
        bridged: Boolean,
        timeMs: Long,
        reliable: Boolean
    ) {
        if (calibration?.manual == true) return
        val start = stretchStartMs
        if (podMeters == null || !reliable) {
            reset()
            return
        }
        if (start == null || afterGap || bridged || timeMs <= start) {
            begin(timeMs)
            return
        }
        stretchGpsM += segmentMeters
        stretchPodM += podMeters
        if (timeMs - start < MIN_STRETCH_MS || stretchGpsM < MIN_STRETCH_M) return
        if (stretchPodM > 0 && stretchGpsM / stretchPodM in PLAUSIBLE_FACTOR) {
            runGpsM += stretchGpsM
            runPodM += stretchPodM
        }
        begin(timeMs)
        if (calibration == null && runGpsM >= MIN_RUN_DISTANCE_M) calibrateFirst()
    }

    fun reset() {
        stretchStartMs = null
        stretchGpsM = 0.0
        stretchPodM = 0.0
    }

    /** The calibration to store when the run is saved; null when the run changes nothing. */
    fun result(): PodCalibration? {
        val current = calibration ?: return null
        // The first calibration of this run, if any, when too little came after it
        if (current.manual || runGpsM < MIN_RUN_DISTANCE_M) return current.takeIf { it !== storedAtStart }
        val runFactor = runGpsM / runPodM
        if (runFactor !in PLAUSIBLE_FACTOR) return null
        val weight = current.distanceM + runGpsM
        return PodCalibration(
            factor = (current.factor * current.distanceM + runFactor * runGpsM) / weight,
            distanceM = weight.coerceAtMost(MAX_WEIGHT_M)
        )
    }

    private fun calibrateFirst() {
        val first = PodCalibration(runGpsM / runPodM, runGpsM)
        calibration = first
        factor = first.factor
        runGpsM = 0.0
        runPodM = 0.0
        onFirst(first)
    }

    private fun begin(timeMs: Long) {
        stretchStartMs = timeMs
        stretchGpsM = 0.0
        stretchPodM = 0.0
    }

    companion object {
        const val MIN_STRETCH_MS = StrideLearner.DEFAULT_MIN_DURATION_MS
        const val MIN_STRETCH_M = StrideLearner.DEFAULT_MIN_DISTANCE_M.toDouble()

        /** Good GPS a run needs to calibrate: the first time at once, later at save. */
        const val MIN_RUN_DISTANCE_M = 1_000.0

        /** The most distance the stored factor weighs against a new run. */
        const val MAX_WEIGHT_M = 10_000.0

        /** A pod further off than this is mis-worn or the GPS was wrong. */
        val PLAUSIBLE_FACTOR = 0.7..1.3
    }
}

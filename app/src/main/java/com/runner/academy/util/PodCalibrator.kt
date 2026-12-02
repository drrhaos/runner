package com.runner.academy.util

import com.runner.academy.sensor.PodCalibration

/**
 * One run's foot-pod calibration: the [factor] for the pod's speed (live pace, bridges) and the
 * good-GPS observations that update the stored [PodCalibration].
 *
 * - Stretches are taken like [StrideLearner]'s: accepted, ordinary fixes with a reliable signal
 *   and pod data are summed; one of at least [MIN_STRETCH_MS] and [MIN_STRETCH_M] counts unless
 *   its GPS / pod ratio is a glitch (outside [GLITCH_FREE]), then a new one begins. A gap, a
 *   bridge, an unreliable fix or one without pod data ([reset] on pause) restarts it.
 * - A run calibrates with at least [MIN_RUN_DISTANCE_M] of good GPS and a factor in
 *   [PLAUSIBLE_FACTOR] (outside it the pod is mis-worn).
 * - The factor is frozen for the run, except the first calibration: with none stored, it is
 *   applied as soon as the run calibrates ([approximate] turns false) and handed to [onFirst]
 *   to keep at once.
 * - At save, [result] merges the whole run into the stored calibration, weighted by distance,
 *   the weight capped at [MAX_WEIGHT_M] so old runs fade; a run that calibrated first stands
 *   on its own.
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

    /** This run's counted good-GPS distance, and the pod's over the same stretches. */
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
        if (stretchPodM > 0 && stretchGpsM / stretchPodM in GLITCH_FREE) {
            runGpsM += stretchGpsM
            runPodM += stretchPodM
        }
        begin(timeMs)
        if (calibration == null) runCalibration()?.let(::calibrateFirst)
    }

    /** Drops the stretch in progress (pause, standing still). */
    fun reset() {
        begin(null)
    }

    /** The calibration to store when the run is saved; null when the run changes nothing. */
    fun result(): PodCalibration? {
        if (storedAtStart?.manual == true) return null
        val run = runCalibration() ?: return null
        val stored = storedAtStart ?: return run
        val weight = stored.distanceM + run.distanceM
        return PodCalibration(
            factor = (stored.factor * stored.distanceM + run.factor * run.distanceM) / weight,
            distanceM = weight.coerceAtMost(MAX_WEIGHT_M)
        )
    }

    /** This run's own calibration so far; null without enough good GPS or with an implausible factor. */
    private fun runCalibration(): PodCalibration? {
        if (runGpsM < MIN_RUN_DISTANCE_M) return null
        val factor = runGpsM / runPodM
        return if (factor in PLAUSIBLE_FACTOR) PodCalibration(factor, runGpsM.coerceAtMost(MAX_WEIGHT_M)) else null
    }

    private fun calibrateFirst(first: PodCalibration) {
        calibration = first
        factor = first.factor
        onFirst(first)
    }

    private fun begin(timeMs: Long?) {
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

        /** A pod further off than this over a run is mis-worn. */
        val PLAUSIBLE_FACTOR = 0.7..1.3

        /** A stretch further off than this is a GPS or pod glitch, not the pod's error. */
        val GLITCH_FREE = 0.5..2.0
    }
}

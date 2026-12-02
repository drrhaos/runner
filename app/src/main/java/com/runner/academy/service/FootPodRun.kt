package com.runner.academy.service

import com.runner.academy.sensor.PodCalibration
import com.runner.academy.util.PodCalibrator

/**
 * One workout's foot pod: its [FootPodTracker] and [PodCalibrator] behind what the service
 * needs, so the service only forwards its events.
 *
 * - [bridgeFactor] is frozen for the run (the stored factor at the start, or the restored run's
 *   [frozenBridgeFactor]): the save path bridges with the same one
 *   ([com.runner.academy.data.WorkoutSession.podFactor]).
 * - [liveFactor] is the pace's: the stored one, or the first calibration as soon as it is made.
 * - Each accepted fix's pod distance since the previous one goes to the calibrator; [finish]
 *   keeps what the run learned. A first calibration is kept at once ([save]).
 */
class FootPodRun(
    private val tracker: FootPodTracker,
    stored: PodCalibration?,
    frozenBridgeFactor: Double? = null,
    private val save: (PodCalibration) -> Unit
) {
    private val calibrator = PodCalibrator(stored, onFirst = save)
    private var lastAcceptedPodM: Float? = null

    val bridgeFactor: Double = frozenBridgeFactor ?: stored?.factor ?: 1.0

    val liveFactor: Double get() = calibrator.factor

    /** No calibration yet: the pod's pace is an estimate. */
    val approximate: Boolean get() = calibrator.approximate

    fun start(initialPodM: Double = 0.0) = tracker.start(initialPodM)

    fun stop() = tracker.stop()

    fun pause() {
        tracker.pause()
        calibrator.reset()
        lastAcceptedPodM = null
    }

    fun resume() = tracker.resume()

    /** Standing still: the calibration stretch would mix in time without running. */
    fun onStill() = calibrator.reset()

    fun at(elapsedNanos: Long): FootPodTracker.Reading? = tracker.at(elapsedNanos)

    /** The live pace's pod: its distance while fresh, with the live factor; null otherwise. */
    fun podTick(nowNanos: Long): LivePaceTracker.PodTick? {
        if (!tracker.isFresh(nowNanos)) return null
        val podM = tracker.at(nowNanos)?.podM ?: return null
        return LivePaceTracker.PodTick(podM, liveFactor, approximate)
    }

    /** Feeds the newest fresh reading to [autoPause] at its own time, its speed calibrated (true speeds). */
    fun feed(autoPause: AutoPauseController, nowNanos: Long) {
        val latest = tracker.latest(nowNanos) ?: return
        autoPause.onPod(latest.elapsedNanos / NANOS_PER_MS, latest.speedMps * liveFactor, latest.cadence)
    }

    /** An accepted fix with the pod's [reading] of its moment (null: none). */
    fun onAccepted(reading: FootPodTracker.Reading?, segmentMeters: Float, afterGap: Boolean, bridged: Boolean, timeMs: Long, reliable: Boolean) {
        val podM = reading?.podM
        val since = lastAcceptedPodM
        val podMeters = if (podM != null && since != null && podM >= since) (podM - since).toDouble() else null
        lastAcceptedPodM = podM
        calibrator.onAccepted(segmentMeters, podMeters, afterGap, bridged, timeMs, reliable)
    }

    /** At the save: what the run learned goes into the stored calibration. */
    fun finish() {
        calibrator.result()?.let(save)
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
    }
}

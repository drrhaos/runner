package com.runner.academy.gpsreplay

import com.runner.academy.data.LocationSource
import com.runner.academy.gpsreplay.SyntheticRun.Phase
import com.runner.academy.sensor.PodCalibration
import com.runner.academy.util.TrackDataJson
import com.runner.academy.util.TrackGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The foot pod on the bench: its readings go into the points, its cadence before the phone's,
 * a GPS silence is bridged by its calibrated distance (live = saved), the run calibrates it,
 * and a restore goes on with its distance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FootPodReplayTest {

    /** 3 km at 3 m/s (180 steps/min with a 1 m stride); the pod reads 10 % short. */
    private fun run(pod: SyntheticRun.Pod = SyntheticRun.Pod(), gapSec: IntRange? = null) = SyntheticRun(
        route = SyntheticRun.blockLoop(3),
        phases = listOf(Phase.Run(3_000.0, 3.0)),
        strideM = 1.0,
        gapSec = gapSec,
        pod = pod
    )

    private fun savedPoints(result: SessionReplayResult) = TrackDataJson.parse(result.savedWorkout.trackData)!!.points

    @Test
    fun `the points carry the pod's speed, step and distance, its cadence in steps`() {
        val result = SessionReplay.run(run(SyntheticRun.Pod(doubled = true)), ReplaySettings())

        val points = savedPoints(result).drop(5)
        assertTrue(points.all { it.podMps != null && it.podM != null })
        assertEquals(2.7f, points.map { it.podMps!! }.average().toFloat(), 0.1f)
        // The pod counts one foot (90), the points have steps
        assertEquals(180f, points.map { it.cadence!! }.average().toFloat(), 3f)
        assertTrue(points.zipWithNext().all { (a, b) -> b.podM!! >= a.podM!! })
    }

    @Test
    fun `a GPS silence is bridged by the calibrated pod, live and saved alike`() {
        val result = SessionReplay.run(
            run(gapSec = 300..420),
            ReplaySettings(podCalibration = PodCalibration(factor = 1 / 0.9, distanceM = 10_000.0))
        )

        val points = savedPoints(result)
        assertTrue(points.any { it.source == LocationSource.FOOT_POD.name })
        val saved = TrackGeometry.totalDistanceMeters(points).toDouble()
        assertEquals(3_000.0, saved, 60.0)
        assertEquals(result.distanceM, saved, 15.0)
    }

    @Test
    fun `an uncalibrated pod is calibrated by the run`() {
        val result = SessionReplay.run(run(), ReplaySettings())

        val first = result.podCalibrations.first()
        assertEquals(1 / 0.9, first.factor, 0.03)
        assertEquals(1 / 0.9, result.podCalibrations.last().factor, 0.03)
        assertTrue(result.podCalibrations.last().distanceM > 2_000.0)
    }

    @Test
    fun `a restore goes on with the pod's distance`() {
        val result = SessionReplay.run(run(), ReplaySettings(), events = listOf(ReplayEvent.KillAndRestore(atSec = 400, downSec = 10)))

        val points = savedPoints(result).filter { it.podM != null }
        assertTrue(points.zipWithNext().all { (a, b) -> b.podM!! >= a.podM!! })
        assertTrue(points.last().podM!! > 2_000f)
    }
}

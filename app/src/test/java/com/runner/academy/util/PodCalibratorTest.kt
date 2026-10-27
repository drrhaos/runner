package com.runner.academy.util

import com.runner.academy.sensor.PodCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodCalibratorTest {

    private var timeMs = 0L

    /** [seconds] of 1 s fixes: [gpsMps] by GPS, [podMps] by the pod. */
    private fun PodCalibrator.run(seconds: Int, gpsMps: Float, podMps: Double, reliable: Boolean = true) {
        repeat(seconds) {
            timeMs += 1_000
            onAccepted(gpsMps, podMps, afterGap = false, bridged = false, timeMs = timeMs, reliable = reliable)
        }
    }

    @Test
    fun `uncalibrated is 1 and approximate`() {
        val c = PodCalibrator(stored = null)
        assertEquals(1.0, c.factor, 0.0)
        assertTrue(c.approximate)
    }

    @Test
    fun `the first calibration applies after 1 km of good GPS`() {
        var first: PodCalibration? = null
        val c = PodCalibrator(stored = null) { first = it }

        c.run(300, gpsMps = 3.1f, podMps = 3.0) // 930 m
        assertTrue(c.approximate)

        c.run(60, gpsMps = 3.1f, podMps = 3.0)
        assertFalse(c.approximate)
        assertEquals(3.1 / 3.0, c.factor, 1e-6)
        assertEquals(c.factor, first!!.factor, 0.0)
        assertTrue(first!!.distanceM >= PodCalibrator.MIN_RUN_DISTANCE_M)
    }

    @Test
    fun `a stored factor stays frozen for the run, the run is merged at save`() {
        val stored = PodCalibration(factor = 1.0, distanceM = 3_000.0)
        val c = PodCalibrator(stored)

        c.run(1_000, gpsMps = 3.3f, podMps = 3.0) // 3.3 km at 1.1

        assertEquals(1.0, c.factor, 0.0)
        assertFalse(c.approximate)
        val saved = c.result()!!
        assertEquals((1.0 * 3_000 + 1.1 * 3_300) / 6_300, saved.factor, 1e-3)
        assertEquals(6_300.0, saved.distanceM, 50.0)
    }

    @Test
    fun `the weight of past runs is capped`() {
        val c = PodCalibrator(PodCalibration(factor = 1.0, distanceM = PodCalibrator.MAX_WEIGHT_M))
        c.run(1_000, gpsMps = 3.3f, podMps = 3.0)
        assertEquals(PodCalibrator.MAX_WEIGHT_M, c.result()!!.distanceM, 0.0)
    }

    @Test
    fun `less than 1 km of good GPS changes nothing at save`() {
        val c = PodCalibrator(PodCalibration(factor = 1.0, distanceM = 3_000.0))
        c.run(250, gpsMps = 3.3f, podMps = 3.0)
        assertNull(c.result())
    }

    @Test
    fun `stretches far off 1 are GPS or pod glitches`() {
        val c = PodCalibrator(stored = null)
        c.run(1_000, gpsMps = 7.0f, podMps = 3.0)
        assertTrue(c.approximate)
        assertNull(c.result())
    }

    @Test
    fun `an unreliable signal, a gap or a bridge breaks the stretch`() {
        val c = PodCalibrator(stored = null)
        repeat(400) {
            timeMs += 1_000
            // Every 20 s something breaks the stretch before it is 30 s long
            val broken = it % 20 == 0
            c.onAccepted(3.1f, 3.0, afterGap = broken && it % 40 == 0, bridged = broken && it % 40 != 0, timeMs = timeMs, reliable = true)
        }
        c.run(20, gpsMps = 3.1f, podMps = 3.0, reliable = false)
        assertTrue(c.approximate)
        assertNull(c.result())
    }

    @Test
    fun `a manual factor is never changed by runs`() {
        val c = PodCalibrator(PodCalibration(factor = 0.97, distanceM = 0.0, manual = true))
        c.run(2_000, gpsMps = 3.3f, podMps = 3.0)
        assertEquals(0.97, c.factor, 0.0)
        assertFalse(c.approximate)
        assertNull(c.result())
    }

    @Test
    fun `after the first calibration the rest of the run is merged at save`() {
        val c = PodCalibrator(stored = null)
        c.run(1_000, gpsMps = 3.3f, podMps = 3.0)
        val first = c.factor
        val saved = c.result()!!
        assertEquals(1.1, first, 1e-3)
        assertEquals(1.1, saved.factor, 1e-3)
        assertEquals(3_300.0, saved.distanceM, 50.0)
    }

    @Test
    fun `a pod off by more than the plausible range is not calibrated`() {
        val c = PodCalibrator(stored = null)
        c.run(1_000, gpsMps = 4.2f, podMps = 3.0) // 1.4
        assertTrue(c.approximate)
        assertNull(c.result())
    }

    @Test
    fun `a run with the first calibration keeps all its good GPS`() {
        val c = PodCalibrator(stored = null)
        c.run(550, gpsMps = 3.3f, podMps = 3.0) // 1.8 km
        val saved = c.result()!!
        assertEquals(1.1, saved.factor, 1e-3)
        // All but the last unfinished stretch
        assertEquals(1_800.0 - PodCalibrator.MIN_STRETCH_M / 2, saved.distanceM, PodCalibrator.MIN_STRETCH_M / 2)
    }
}

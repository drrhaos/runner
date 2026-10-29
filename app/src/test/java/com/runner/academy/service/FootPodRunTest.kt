package com.runner.academy.service

import com.runner.academy.sensor.FakeFootPodSensor
import com.runner.academy.sensor.PodCalibration
import com.runner.academy.sensor.SensorLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FootPodRunTest {

    private val s = 1_000_000_000L
    private var now = 1_000 * s
    private var wallMs = 1_700_000_000_000L
    private val sensor = FakeFootPodSensor(SensorLink.CONNECTED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val saved = mutableListOf<PodCalibration>()

    private fun run(stored: PodCalibration? = null, frozen: Double? = null) = FootPodRun(
        FootPodTracker(sensor, cadenceDoubled = false, phoneCadence = { null }, onCadenceDoubled = {}, clockNanos = { now }, scope = scope),
        stored = stored,
        frozenBridgeFactor = frozen,
        save = { saved += it }
    )

    /** [seconds] of good GPS at [gpsMps] with the pod reading [podMps]. */
    private fun FootPodRun.go(seconds: Int, gpsMps: Float, podMps: Double) {
        repeat(seconds) {
            now += s
            wallMs += 1_000
            sensor.emit(now, speedMps = podMps)
            onAccepted(at(now), segmentMeters = gpsMps, afterGap = false, bridged = false, timeMs = wallMs, reliable = true)
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `uncalibrated, bridges and pace use 1 and the pace is approximate`() {
        val r = run()
        assertEquals(1.0, r.bridgeFactor, 0.0)
        assertEquals(1.0, r.liveFactor, 0.0)
        assertTrue(r.approximate)
    }

    @Test
    fun `the first calibration applies to the pace at once and is kept, bridges stay frozen`() {
        val r = run()
        r.start()
        r.go(400, gpsMps = 3.3f, podMps = 3.0)

        assertFalse(r.approximate)
        assertEquals(1.1, r.liveFactor, 0.01)
        assertEquals(1.0, r.bridgeFactor, 0.0)
        assertEquals(1.1, saved.single().factor, 0.01)
    }

    @Test
    fun `finish keeps the run's calibration`() {
        val r = run(stored = PodCalibration(1.0, 3_000.0))
        r.start()
        r.go(1_000, gpsMps = 3.3f, podMps = 3.0)
        r.finish()
        assertTrue(saved.single().factor > 1.0)
    }

    @Test
    fun `a pause breaks the stretch and stops the distance`() {
        val r = run()
        r.start()
        r.go(20, gpsMps = 3.0f, podMps = 3.0)
        r.pause()
        val before = r.at(now)!!.podM!!
        repeat(10) { now += s; sensor.emit(now) }
        assertEquals(before, r.at(now)!!.podM!!, 0.01f)
        r.resume()
    }

    @Test
    fun `a restored run goes on from its distance and its frozen factor`() {
        val r = run(stored = PodCalibration(1.2, 5_000.0), frozen = 1.05)
        r.start(initialPodM = 500.0)
        now += s
        sensor.emit(now)
        assertEquals(1.05, r.bridgeFactor, 0.0)
        assertEquals(500f, r.at(now)!!.podM!!, 0.01f)
    }

    @Test
    fun `no reading, no observation`() {
        val r = run()
        r.start()
        r.onAccepted(null, 3f, afterGap = false, bridged = false, timeMs = wallMs, reliable = true)
        assertNull(r.at(now))
    }
}

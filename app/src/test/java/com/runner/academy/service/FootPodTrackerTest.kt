package com.runner.academy.service

import com.runner.academy.sensor.FakeFootPodSensor
import com.runner.academy.sensor.SensorLink
import com.runner.academy.util.CadenceNormalizer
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

class FootPodTrackerTest {

    private val s = 1_000_000_000L
    private var now = 1_000 * s
    private val sensor = FakeFootPodSensor(SensorLink.CONNECTED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var phoneCadence: Float? = null
    private var learned: Boolean? = null

    private fun tracker(doubled: Boolean? = false) = FootPodTracker(
        sensor,
        cadenceDoubled = doubled,
        phoneCadence = { phoneCadence },
        onCadenceDoubled = { learned = it },
        clockNanos = { now },
        scope = scope
    )

    /** [seconds] readings a second apart, [now] moving with them. */
    private fun run(seconds: Int, speedMps: Double = 3.0, cadence: Int = 170) {
        repeat(seconds) {
            now += s
            sensor.emit(now, speedMps = speedMps, cadence = cadence)
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `start takes the workout lease, stop gives it back`() {
        val t = tracker()
        t.start()
        assertEquals(listOf("workout"), sensor.owners)
        t.stop()
        assertEquals(emptyList<String>(), sensor.owners)
    }

    @Test
    fun `a fix takes the reading of its moment`() {
        val t = tracker()
        t.start()
        sensor.emit(now - 2 * s, speedMps = 3.2, cadence = 172, stepM = 1.1)

        val r = t.at(now)!!
        assertEquals(172f, r.cadence!!, 0f)
        assertEquals(1.1f, r.stepM!!, 1e-6f)
        assertEquals(3.2f, r.speedMps!!, 1e-6f)
        assertNull(t.at(now + 10 * s)?.cadence)
    }

    @Test
    fun `a doubled pod's cadence is in steps`() {
        val t = tracker(doubled = true)
        t.start()
        sensor.emit(now, cadence = 86)
        assertEquals(172f, t.at(now)!!.cadence!!, 0f)
    }

    @Test
    fun `the pod's distance is its speed over time, still during a pause`() {
        val t = tracker()
        t.start()
        run(10, speedMps = 3.0)
        assertEquals(27.0, t.at(now)!!.podM!!.toDouble(), 0.01) // 9 intervals

        t.pause()
        run(20, speedMps = 3.0)
        assertEquals(27.0, t.at(now)!!.podM!!.toDouble(), 0.01)

        t.resume()
        run(10, speedMps = 3.0)
        // Ten intervals: the one from the last paused reading is run already
        assertEquals(57.0, t.at(now)!!.podM!!.toDouble(), 0.01)
    }

    @Test
    fun `a long silence of the pod adds no distance across it`() {
        val t = tracker()
        t.start()
        run(2)
        now += 60 * s
        run(2)
        assertEquals(6.0 + 3.0 * FootPodTracker.MAX_SAMPLE_GAP_S, t.at(now)!!.podM!!.toDouble(), 0.01)
    }

    @Test
    fun `a late fix gets the distance of its own moment`() {
        val t = tracker()
        t.start()
        run(10, speedMps = 2.0)
        val fiveAgo = now - 5 * s
        assertEquals(8.0, t.at(fiveAgo)!!.podM!!.toDouble(), 0.01)
    }

    @Test
    fun `fresh means a reading in the last 5 s`() {
        val t = tracker()
        t.start()
        assertFalse(t.isFresh(now))
        run(1)
        assertTrue(t.isFresh(now + 4 * s))
        assertFalse(t.isFresh(now + 6 * s))
        assertEquals(3.0, t.latest(now)!!.speedMps, 0.0)
    }

    @Test
    fun `an unknown doubling is found while running and kept`() {
        val t = tracker(doubled = null)
        t.start()
        phoneCadence = 172f
        run(CadenceNormalizer.MIN_SAMPLES, cadence = 86)
        assertEquals(true, learned)
        assertEquals(172f, t.at(now)!!.cadence!!, 0f)
    }

    @Test
    fun `a known doubling is not looked for again`() {
        val t = tracker(doubled = false)
        t.start()
        phoneCadence = 172f
        run(CadenceNormalizer.MIN_SAMPLES * 2, cadence = 86)
        assertNull(learned)
    }
}

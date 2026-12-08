package com.runner.academy.debug

import com.runner.academy.sensor.FootPodSample
import com.runner.academy.sensor.HeartRateSample
import com.runner.academy.sensor.SensorLink
import com.runner.academy.util.RrIntervals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimulatedRunScenarioTest {

    private fun at(sec: Int) = SimulatedRunScenario.at(sec * 1_000L)

    @Test
    fun `a normal stretch is a connected sine between 120 and 170 with the pod running`() {
        val values = (0 until 60).map { at(it) }
        assertTrue(values.all { it.link == SensorLink.CONNECTED && it.heartSample && it.pod != null })
        val bpms = values.map { it.bpm!! }
        assertTrue(bpms.all { it in 120..170 })
        assertTrue(bpms.toSet().size > 10)
    }

    @Test
    fun `each state of the tile comes once in four minutes`() {
        // Silence while connected, longer than the 15 s grey value: the value goes grey, then dashes
        for (sec in 60 until 80) {
            assertEquals(SimulatedRunScenario.Step(SensorLink.CONNECTED, null, heartSample = false, pod = null), at(sec))
        }
        assertTrue(at(59).heartSample && at(80).heartSample)
        // No contact: the heart rate has no value, the pod goes on
        assertTrue(at(125).heartSample && at(125).bpm == null && at(125).pod != null)
        // Searching, long enough for the lost voice
        assertEquals(SimulatedRunScenario.Step(SensorLink.CONNECTING, null, heartSample = false, pod = null), at(200))
        assertTrue(at(230).heartSample && at(230).bpm != null)
    }

    @Test
    fun `the scenario repeats every four minutes`() {
        for (sec in listOf(0, 65, 125, 200, 230)) assertEquals(at(sec), at(sec + 240))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SimulatedDeviceTest {

    private val scope = TestScope()
    private val device = SimulatedDevice(
        scope.backgroundScope,
        clockNanos = { scope.testScheduler.currentTime * 1_000_000L },
        wallMs = { scope.testScheduler.currentTime }
    )
    private val beats = mutableListOf<HeartRateSample>()
    private val pod = mutableListOf<FootPodSample>()

    init {
        device.heartRate.samples.onEach { beats += it }.launchIn(scope.backgroundScope)
        device.footPod.samples.onEach { pod += it }.launchIn(scope.backgroundScope)
    }

    private fun play(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    @Test
    fun `idle without a lease, either type's lease plays both`() {
        play(5_000)
        assertEquals(SensorLink.IDLE, device.heartRate.status.value.link)
        assertTrue(beats.isEmpty() && pod.isEmpty())

        val lease = device.footPod.acquire("workout")
        play(10_000)
        assertEquals(SensorLink.CONNECTED, device.heartRate.status.value.link)
        assertEquals(SensorLink.CONNECTED, device.footPod.status.value.link)
        assertTrue(beats.size >= 9 && pod.size >= 9)

        lease.release()
        play(1_000)
        assertEquals(SensorLink.IDLE, device.footPod.status.value.link)
    }

    @Test
    fun `samples come once a second`() {
        device.heartRate.acquire("workout")
        play(5_000)
        assertEquals(6, beats.size)
        assertEquals(1_000_000_000L, beats[1].elapsedNanos - beats[0].elapsedNanos)
    }

    @Test
    fun `heart rate carries plausible RR that add up to the time played`() {
        device.heartRate.acquire("workout")
        play(50_000)
        val rr = beats.flatMap { it.rrMs }
        assertTrue(rr.all(RrIntervals::plausible))
        assertEquals(50_000.0, rr.sum().toDouble(), 1_500.0)
    }

    @Test
    fun `no contact stops heart rate and RR, the pod goes on`() {
        device.heartRate.acquire("workout")
        play(120_500)
        beats.clear()
        pod.clear()
        play(10_000)
        assertTrue(beats.isNotEmpty() && beats.all { it.bpm == null && it.rrMs.isEmpty() })
        assertTrue(pod.isNotEmpty() && pod.all { it.speedMps != null })
    }

    @Test
    fun `silent stretches silence both types`() {
        device.heartRate.acquire("workout")
        play(185_000)
        beats.clear()
        pod.clear()
        play(10_000)
        assertTrue(beats.isEmpty() && pod.isEmpty())
        assertEquals(SensorLink.CONNECTING, device.footPod.status.value.link)
    }

    @Test
    fun `the pod runs at a plausible cadence and step, its speed reads low`() {
        device.footPod.acquire("workout")
        play(30_000)
        val sample = pod.last()
        val step = SimulatedRunScenario.at(29_000).pod!!
        assertTrue(sample.cadence!! in 160..180)
        assertTrue(sample.stepM!! in 0.9..1.3)
        assertEquals(step.trueSpeedMps * SimulatedRunScenario.POD_SPEED_ERROR, sample.speedMps!!, 0.05)
    }
}

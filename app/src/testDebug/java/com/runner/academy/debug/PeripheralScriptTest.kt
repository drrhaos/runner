package com.runner.academy.debug

import com.runner.academy.sensor.HeartRateMeasurement.Contact
import com.runner.academy.sensor.HeartRateParser
import com.runner.academy.sensor.RscParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralScriptTest {

    private fun play(scenario: PeripheralScenario, seconds: IntRange): List<PeripheralScript.Tick> {
        val script = PeripheralScript(scenario)
        return (0..seconds.last).map { script.at(it * 1_000L) }.drop(seconds.first)
    }

    @Test
    fun `steady sends both, every second, the pod's distance every third`() {
        val ticks = play(PeripheralScenario.STEADY, 0..59)
        assertTrue(ticks.all { it.online && it.heartRate != null && it.rsc != null })
        val hr = ticks.map { HeartRateParser.parse(it.heartRate!!)!! }
        assertTrue(hr.all { it.contact == Contact.DETECTED && it.bpm in 120..170 })
        assertEquals(60_000.0, hr.flatMap { it.rrMs }.sum().toDouble(), 1_500.0)
        val pod = ticks.map { RscParser.parse(it.rsc!!)!! }
        assertTrue(pod.all { it.cadence in 160..176 && it.running })
        val distances = pod.mapNotNull { it.totalDistanceM }
        assertEquals(20, distances.size)
        assertTrue(distances.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun `one foot sends half the cadence`() {
        val pod = play(PeripheralScenario.ONE_FOOT, 0..9).map { RscParser.parse(it.rsc!!)!! }
        assertTrue(pod.all { it.cadence in 80..88 })
    }

    @Test
    fun `no contact for a while each minute`() {
        val ticks = play(PeripheralScenario.NO_CONTACT, 0..59)
        val noContact = ticks.map { HeartRateParser.parse(it.heartRate!!)!! }.filter { it.contact == Contact.NOT_DETECTED }
        assertEquals(15, noContact.size)
        assertTrue(noContact.all { it.rrMs.isEmpty() })
    }

    @Test
    fun `dropouts go offline for 20 s each minute`() {
        val ticks = play(PeripheralScenario.DROPOUTS, 0..59)
        val offline = ticks.filter { !it.online }
        assertEquals(20, offline.size)
        assertTrue(offline.all { it.heartRate == null && it.rsc == null })
    }

    @Test
    fun `one profile only sends only it`() {
        val hr = play(PeripheralScenario.HEART_RATE_ONLY, 0..4)
        assertTrue(hr.all { it.heartRate != null && it.rsc == null })
        val pod = play(PeripheralScenario.FOOT_POD_ONLY, 0..4)
        assertTrue(pod.all { it.heartRate == null && it.rsc != null })
        assertNotNull(PeripheralScenario.FOOT_POD_ONLY.types.singleOrNull())
    }
}

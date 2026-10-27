package com.runner.academy.debug

import com.runner.academy.sensor.HeartRateMeasurement.Contact
import com.runner.academy.sensor.HeartRateParser
import com.runner.academy.sensor.RscParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralPacketsTest {

    @Test
    fun `a heart rate packet reads back with contact and RR`() {
        val m = HeartRateParser.parse(PeripheralPackets.heartRate(152, contact = true, rrMs = listOf(400, 395)))!!
        assertEquals(152, m.bpm)
        assertEquals(Contact.DETECTED, m.contact)
        assertEquals(listOf(400, 395), m.rrMs)
    }

    @Test
    fun `no contact is sent as such, without RR`() {
        val m = HeartRateParser.parse(PeripheralPackets.heartRate(152, contact = false, rrMs = emptyList()))!!
        assertEquals(Contact.NOT_DETECTED, m.contact)
        assertEquals(emptyList<Int>(), m.rrMs)
    }

    @Test
    fun `at most nine RR fit one packet, the newest`() {
        val rr = (1..12).map { 400 + it }
        val m = HeartRateParser.parse(PeripheralPackets.heartRate(150, contact = true, rrMs = rr))!!
        assertEquals(rr.takeLast(PeripheralPackets.MAX_RR), m.rrMs)
    }

    @Test
    fun `an RSC packet reads back`() {
        val m = RscParser.parse(PeripheralPackets.rsc(3.25, 170, strideM = 2.3, totalDistanceM = 1234.5, running = true))!!
        assertEquals(3.25, m.speedMps, 1.0 / 256)
        assertEquals(170, m.cadence)
        assertEquals(2.3, m.strideM!!, 0.01)
        assertEquals(1234.5, m.totalDistanceM!!, 0.1)
        assertTrue(m.running)

        assertNull(RscParser.parse(PeripheralPackets.rsc(3.0, 170, strideM = 2.1, totalDistanceM = null, running = true))!!.totalDistanceM)
    }
}

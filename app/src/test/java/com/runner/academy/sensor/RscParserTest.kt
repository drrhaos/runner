package com.runner.academy.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RscParserTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun parse(vararg values: Int) = RscParser.parse(bytes(*values))

    @Test
    fun `speed in 1-256 m per s and cadence with no optional fields`() {
        // 3.5 m/s = 896/256, 172 per minute
        val m = parse(0x00, 0x80, 0x03, 172)!!
        assertEquals(3.5, m.speedMps, 1e-9)
        assertEquals(172, m.cadence)
        assertNull(m.strideM)
        assertNull(m.totalDistanceM)
        assertFalse(m.running)
    }

    @Test
    fun `stride length in centimetres when bit 0 is set`() {
        assertEquals(2.45, parse(0x01, 0x80, 0x03, 86, 0xF5, 0x00)!!.strideM!!, 1e-9)
    }

    @Test
    fun `total distance in decimetres when bit 1 is set, after the stride`() {
        val withStride = parse(0x03, 0x80, 0x03, 86, 0xF5, 0x00, 0x10, 0x27, 0x00, 0x00)!!
        assertEquals(1_000.0, withStride.totalDistanceM!!, 1e-9)

        val alone = parse(0x02, 0x80, 0x03, 86, 0x10, 0x27, 0x00, 0x00)!!
        assertNull(alone.strideM)
        assertEquals(1_000.0, alone.totalDistanceM!!, 1e-9)
    }

    @Test
    fun `bit 2 says running`() {
        assertTrue(parse(0x04, 0x80, 0x03, 172)!!.running)
    }

    @Test
    fun `a packet shorter than its flags promise is dropped`() {
        assertNull(parse())
        assertNull(parse(0x00, 0x80, 0x03))
        assertNull(parse(0x01, 0x80, 0x03, 86, 0xF5))
        assertNull(parse(0x02, 0x80, 0x03, 86, 0x10, 0x27, 0x00))
    }

    @Test
    fun `the sample keeps plausible values, the step is half the stride`() {
        val sample = RscMeasurement(speedMps = 3.5, cadence = 172, strideM = 2.4, totalDistanceM = null, running = true)
            .toSample(7L)
        assertEquals(7L, sample.elapsedNanos)
        assertEquals(3.5, sample.speedMps!!, 1e-9)
        assertEquals(172, sample.cadence)
        assertEquals(1.2, sample.stepM!!, 1e-9)
        assertTrue(sample.running)
    }

    @Test
    fun `implausible values are left out of the sample`() {
        val sample = RscMeasurement(speedMps = 40.0, cadence = 251, strideM = 0.0, totalDistanceM = null, running = false)
            .toSample(7L)
        assertNull(sample.speedMps)
        assertNull(sample.cadence)
        assertNull(sample.stepM)
    }

    @Test
    fun `standing still is a plausible zero speed and cadence`() {
        val sample = RscMeasurement(speedMps = 0.0, cadence = 0, strideM = null, totalDistanceM = null, running = false)
            .toSample(7L)
        assertEquals(0.0, sample.speedMps!!, 1e-9)
        assertEquals(0, sample.cadence)
    }
}

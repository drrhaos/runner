package com.runner.academy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CadenceNormalizerTest {

    /** [count] running seconds at [pod] per minute, the phone counting [phone]. */
    private fun CadenceNormalizer.run(
        count: Int,
        pod: Int,
        phone: Float?,
        speedMps: Double = 3.0,
        running: Boolean = false
    ): Boolean? {
        repeat(count) { add(pod, speedMps, running, phone) }
        return doubled
    }

    @Test
    fun `half the phone cadence means strides of one foot`() {
        val n = CadenceNormalizer()
        assertNull(n.run(CadenceNormalizer.MIN_SAMPLES - 1, pod = 84, phone = 170f))
        assertEquals(true, n.run(1, pod = 84, phone = 170f))
    }

    @Test
    fun `the phone cadence matched means steps`() {
        assertEquals(false, CadenceNormalizer().run(CadenceNormalizer.MIN_SAMPLES, pod = 168, phone = 170f))
    }

    @Test
    fun `without the phone the running range decides`() {
        assertEquals(true, CadenceNormalizer().run(CadenceNormalizer.MIN_SAMPLES, pod = 86, phone = null))
        assertEquals(false, CadenceNormalizer().run(CadenceNormalizer.MIN_SAMPLES, pod = 172, phone = null))
    }

    @Test
    fun `walking and standing do not count`() {
        val n = CadenceNormalizer()
        n.run(CadenceNormalizer.MIN_SAMPLES * 2, pod = 55, phone = 110f, speedMps = 1.2)
        n.run(CadenceNormalizer.MIN_SAMPLES * 2, pod = 0, phone = null, speedMps = 0.0)
        assertNull(n.doubled)
        assertFalse(n.done)
    }

    @Test
    fun `an unclear ratio waits, then gives up after the first minutes`() {
        val n = CadenceNormalizer()
        assertNull(n.run(CadenceNormalizer.MAX_SAMPLES - 1, pod = 130, phone = 180f))
        assertFalse(n.done)
        assertNull(n.run(1, pod = 130, phone = 180f))
        assertTrue(n.done)
    }

    @Test
    fun `once decided the answer stays`() {
        val n = CadenceNormalizer()
        n.run(CadenceNormalizer.MIN_SAMPLES, pod = 84, phone = 170f)
        assertEquals(true, n.run(CadenceNormalizer.MAX_SAMPLES, pod = 170, phone = 170f))
    }

    @Test
    fun `steps per minute double only a doubled cadence`() {
        assertEquals(172, CadenceNormalizer.stepsPerMinute(86, doubled = true))
        assertEquals(172, CadenceNormalizer.stepsPerMinute(172, doubled = false))
        assertEquals(172, CadenceNormalizer.stepsPerMinute(172, doubled = null))
    }

    @Test
    fun `a brisk walk is not taken for strides of one foot`() {
        val n = CadenceNormalizer()
        assertNull(n.run(CadenceNormalizer.MAX_SAMPLES, pod = 118, phone = null, speedMps = 1.8))
    }

    @Test
    fun `the running bit counts a slow run`() {
        assertEquals(true, CadenceNormalizer().run(CadenceNormalizer.MIN_SAMPLES, pod = 80, phone = null, speedMps = 1.7, running = true))
    }

    @Test
    fun `an unclear ratio falls back to the running range`() {
        // The phone in a bag counts badly: 0.7
        assertEquals(false, CadenceNormalizer().run(CadenceNormalizer.MIN_SAMPLES, pod = 168, phone = 240f))
    }
}

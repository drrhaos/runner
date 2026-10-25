package com.runner.academy.util.hrv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DfaTest {

    @Test
    fun `uncorrelated beats give an alpha1 near one half`() {
        assertEquals(0.5, Dfa.alpha1(SyntheticRr.whiteNoise(2_000))!!, 0.12)
    }

    @Test
    fun `one over f beats give an alpha1 near one`() {
        assertEquals(1.0, Dfa.alpha1(SyntheticRr.pinkNoise(2_000))!!, 0.15)
    }

    @Test
    fun `a random walk gives an alpha1 near one and a half`() {
        assertEquals(1.5, Dfa.alpha1(SyntheticRr.brownian(2_000))!!, 0.15)
    }

    @Test
    fun `a two minute window of beats is enough, a shorter series is not`() {
        // Two minutes at 150 beats per minute
        assertEquals(1.0, Dfa.alpha1(SyntheticRr.pinkNoise(300, meanMs = 400.0))!!, 0.3)
        assertNull(Dfa.alpha1(SyntheticRr.whiteNoise(Dfa.MIN_BEATS - 1)))
    }

    @Test
    fun `a flat series has no alpha1`() {
        assertNull(Dfa.alpha1(List(200) { 600.0 }))
    }
}

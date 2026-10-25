package com.runner.academy.ui.workout

import com.runner.academy.util.hrv.HrvAnalysis
import org.junit.Assert.assertEquals
import org.junit.Test

class HrvDisplayTest {

    @Test
    fun `no analysis gives no card`() {
        assertEquals(HrvDisplay.None, HrvDisplay.of(null, 0L))
    }

    @Test
    fun `the analysis is rounded and its windows put on the minutes of the track`() {
        val analysis = HrvAnalysis(
            artifactShare = 0.064f,
            rmssdMs = 41.6,
            alpha1 = listOf(HrvAnalysis.Alpha1Window(timeMs = 1_000_000L + 90_000L, alpha1 = 1.04, bpm = 131, paceMinPerKm = 6.1f)),
            threshold = HrvAnalysis.Threshold(bpm = 149, paceMinPerKm = 5.4f)
        )

        val display = HrvDisplay.of(analysis, trackStartMs = 1_000_000L) as HrvDisplay.Value

        assertEquals(42, display.rmssdMs)
        assertEquals(6, display.artifactPercent)
        assertEquals(false, display.reliable)
        assertEquals(listOf(HrvDisplay.Alpha1Point(1.5f, 1.04f)), display.alpha1)
        assertEquals(149, display.threshold!!.bpm)
    }
}

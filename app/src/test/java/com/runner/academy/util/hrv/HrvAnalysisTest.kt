package com.runner.academy.util.hrv

import com.runner.academy.data.PauseInterval
import com.runner.academy.data.PauseKind
import com.runner.academy.data.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HrvAnalysisTest {

    private val start = 1_000_000_000L

    /**
     * A track of a point a second, running north at [speedAt] m/s, with [rr] (ms) handed to the
     * points in the order they end, each beat into the first point at or after it.
     */
    private fun track(rr: List<Double>, speedAt: (Long) -> Double = { 3.0 }): List<TrackPoint> {
        val ends = ArrayList<Long>()
        var clock = start.toDouble()
        rr.forEach { clock += it; ends += clock.roundToInt().toLong() }
        val last = ends.last()
        val byPoint = HashMap<Long, MutableList<Int>>()
        ends.forEachIndexed { i, end ->
            val second = (end - start + 999) / 1000
            byPoint.getOrPut(second) { ArrayList() } += rr[i].roundToInt()
        }
        var lat = 55.0
        return (0..(last - start + 999) / 1000).map { s ->
            if (s > 0) lat += speedAt(start + s * 1000) / 111_195.0
            TrackPoint(lat, 37.0, start + s * 1000, 5f, 3f, null, rr = byPoint[s])
        }
    }

    @Test
    fun `beats get their time back from the point they came with`() {
        val points = listOf(
            TrackPoint(55.0, 37.0, start, 5f, 3f, null, rr = listOf(500, 600)),
            TrackPoint(55.0, 37.0, start + 1_000, 5f, 3f, null, rr = listOf(1000))
        )

        val beats = RrBeats.of(points, null)

        assertEquals(listOf(start - 600, start, start + 1_000), beats.map { it.endMs })
        assertEquals(listOf(500, 600, 1000), beats.map { it.intervalMs })
    }

    @Test
    fun `beats inside a pause are left out`() {
        val points = listOf(
            TrackPoint(55.0, 37.0, start, 5f, 3f, null, rr = listOf(500)),
            // Came with the first fix after a minute's pause: the earlier ones were in the pause
            TrackPoint(55.0, 37.0, start + 60_000, 5f, 3f, null, rr = listOf(600, 600, 600))
        )
        val pauses = listOf(PauseInterval(start + 1_000, start + 59_500, PauseKind.AUTO))

        assertEquals(listOf(start, start + 60_000), RrBeats.of(points, pauses).map { it.endMs })
    }

    @Test
    fun `a beat far off its neighbours is an artifact`() {
        val rr = MutableList(40) { 600.0 + (it % 3) * 5 }
        rr[20] = 1_200.0 // a missed beat
        rr[30] = 300.0 // an extra one

        val beats = RrBeats.of(track(rr), null)

        assertEquals(listOf(20, 30), beats.indices.filter { beats[it].artifact })
    }

    @Test
    fun `rmssd is taken over the first five minutes of clean beats`() {
        // 600 / 620 alternating: every difference is 20 ms; then 10 min of wild swings that must not count
        val calm = List(500) { if (it % 2 == 0) 600.0 else 620.0 }
        val later = List(1_000) { if (it % 2 == 0) 560.0 else 640.0 }

        val analysis = HrvAnalysis.of(track(calm + later), null)!!

        assertEquals(20.0, analysis.rmssdMs!!, 0.5)
    }

    @Test
    fun `alpha1 falls across the run and the threshold is found where it crosses 0_75`() {
        // 12 min of correlated easy running (~120 bpm, 2.5 m/s), then 12 min of uncorrelated harder running (~150, 3.5 m/s)
        val easy = SyntheticRr.pinkNoise(1_440, meanMs = 500.0, sdMs = 20.0)
        val hard = SyntheticRr.whiteNoise(1_800, meanMs = 400.0, sdMs = 10.0)
        val switchAt = start + (easy.sum()).toLong()

        val analysis = HrvAnalysis.of(track(easy + hard) { if (it < switchAt) 2.5 else 3.5 }, null)!!

        assertTrue(analysis.alpha1.first().alpha1 > 0.8)
        assertTrue(analysis.alpha1.last().alpha1 < 0.7)
        assertNotNull(analysis.threshold)
        val threshold = analysis.threshold!!
        assertTrue("bpm ${threshold.bpm}", threshold.bpm in 118..152)
        assertTrue("pace ${threshold.paceMinPerKm}", threshold.paceMinPerKm!! in 4.7f..6.7f)
        assertTrue(analysis.reliable)
    }

    @Test
    fun `no crossing gives no threshold`() {
        val analysis = HrvAnalysis.of(track(SyntheticRr.pinkNoise(1_800, meanMs = 500.0)), null)!!

        assertTrue(analysis.alpha1.isNotEmpty())
        assertNull(analysis.threshold)
    }

    @Test
    fun `many artifacts make the analysis unreliable`() {
        val rr = SyntheticRr.pinkNoise(1_200, meanMs = 500.0).toMutableList()
        for (i in rr.indices step 12) rr[i] = rr[i] * 2 // 8 % missed beats

        val analysis = HrvAnalysis.of(track(rr), null)!!

        assertEquals(0.083f, analysis.artifactShare, 0.01f)
        assertFalse(analysis.reliable)
    }

    @Test
    fun `a track without RR or with too few has no analysis`() {
        assertNull(HrvAnalysis.of(track(List(10) { 600.0 }).map { it.copy(rr = null) }, null))
        assertNull(HrvAnalysis.of(track(List(30) { 600.0 }), null))
    }
}

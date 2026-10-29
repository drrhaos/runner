package com.runner.academy.util

import com.runner.academy.data.PauseInterval
import com.runner.academy.data.PauseKind
import com.runner.academy.data.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackStepLengthTest {

    private val start = 1_000_000L
    private fun at(sec: Int) = start + sec * 1_000L
    private fun point(sec: Int, step: Float?) = TrackPoint(55.75, 37.60, at(sec), 5f, 3f, null, stepM = step)

    @Test
    fun `the step length is averaged over moving time`() {
        // 200 s at 1.0 m, 100 s at 1.3 m; an auto-pause takes 100 s of the first part away
        val points = (0..200 step 2).map { point(it, 1.0f) } + (202..300 step 2).map { point(it, 1.3f) }
        val pauses = listOf(PauseInterval(at(0), at(100), PauseKind.AUTO))

        assertEquals(1.1f, TrackStepLength.average(points, null)!!, 0.01f)
        assertEquals(1.15f, TrackStepLength.average(points, pauses)!!, 0.01f)
    }

    @Test
    fun `no step lengths or under a minute give none`() {
        assertNull(TrackStepLength.average((0..600 step 2).map { point(it, null) }, null))
        assertNull(TrackStepLength.average((0..58 step 2).map { point(it, 1.1f) }, null))
    }
}

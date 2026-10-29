package com.runner.academy.util

import com.runner.academy.data.TrackData
import com.runner.academy.data.TrackPoint
import com.runner.academy.data.WorkoutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RrIntervalsTest {

    private fun point(sec: Int, rr: List<Int>? = null, lat: Double = 55.75 + sec * 0.0001) =
        TrackPoint(lat, 37.60, 1_000_000L + sec * 1_000L, 5f, 3f, null, rr = rr)

    @Test
    fun `beats go into the first point at or after their end`() {
        val points = listOf(point(0), point(1), point(2))
        val beats = listOf(
            RrIntervals.Beat(999_000L, 500), // before the track: the first point
            RrIntervals.Beat(1_000_000L, 510), // at the first point
            RrIntervals.Beat(1_000_400L, 250), // too short
            RrIntervals.Beat(1_001_500L, 600),
            RrIntervals.Beat(1_009_000L, 700) // after the track
        )

        assertEquals(listOf(listOf(500, 510), null, listOf(600)), RrIntervals.distribute(points, beats).map { it.rr })
    }

    @Test
    fun `a carry hands dropped beats to the next kept point and the end to the last`() {
        val carry = RrIntervals.Carry()
        val kept = mutableListOf<TrackPoint>()

        carry.drop(point(0, listOf(400)))
        kept += carry.into(point(1, listOf(410)))
        kept += carry.into(point(2))
        carry.drop(point(3, listOf(420)))
        carry.closeInto(kept)

        assertEquals(listOf(listOf(400, 410), listOf(420)), kept.map { it.rr })
    }

    @Test
    fun `cleaning a track keeps the beats of a removed point`() {
        // The middle point is off the map: removed, its beats go into the next one
        val points = (0 until 20).map { point(it * 3, listOf(400 + it)) }.toMutableList()
        points[10] = points[10].copy(latitude = 91.0)
        val track = TrackData(points, 0f, 0L, 0f, 0f, points.first().timestamp, points.last().timestamp)

        val cleaned = WorkoutDataCleaner.cleanTrackData(track, WorkoutType.EASY_RUN)

        assertEquals(points.flatMap { it.rr!! }, cleaned.points.flatMap { it.rr.orEmpty() })
        assertEquals(listOf(410, 411), cleaned.points[10].rr)
    }

    @Test
    fun `saving a track keeps the beats of a merged near duplicate`() {
        // The second fix is 1 m from the first: merged away, its beats go into the third
        val points = listOf(
            point(0, listOf(500)),
            point(1, listOf(501), lat = 55.75 + 0.00001),
            point(5, listOf(502), lat = 55.75 + 0.0005)
        )

        val saved = TrackSanitizer.sanitize(points, WorkoutType.EASY_RUN)

        assertEquals(listOf(500, 501, 502), saved.flatMap { it.rr.orEmpty() })
        assertNull(saved.firstOrNull { it.rr?.contains(501) == true && it.timestamp == points[1].timestamp })
    }
}

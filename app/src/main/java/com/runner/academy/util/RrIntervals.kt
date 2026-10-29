package com.runner.academy.util

import com.runner.academy.data.TrackPoint

/** RR intervals of a track ([TrackPoint.rr]): what is kept, and how timed beats find their point. */
object RrIntervals {

    /** Shorter than this is 200 beats per minute and up: a double-counted beat, not a heart beat. */
    const val MIN_MS = 300

    /** Longer than this is under 30 beats per minute: a missed beat. */
    const val MAX_MS = 2000

    /** One interval that ended at [endMs] (epoch ms) and lasted [ms]. */
    data class Beat(val endMs: Long, val ms: Int)

    /** Whether an interval of [ms] is kept at all; the finer artifact filter runs on analysis. */
    fun plausible(ms: Int): Boolean = ms in MIN_MS..MAX_MS

    /**
     * [points] (in time order) with each plausible beat in the first point at or after its end;
     * beats before the first point go into it, those after the last one are dropped. A point
     * without beats keeps its [TrackPoint.rr].
     */
    fun distribute(points: List<TrackPoint>, beats: List<Beat>): List<TrackPoint> {
        if (points.isEmpty() || beats.isEmpty()) return points
        val byPoint = HashMap<Int, MutableList<Int>>()
        for (beat in beats.sortedBy { it.endMs }) {
            if (!plausible(beat.ms)) continue
            val index = firstAtOrAfter(points, beat.endMs) ?: continue
            byPoint.getOrPut(index) { ArrayList() } += beat.ms
        }
        return points.mapIndexed { i, point -> byPoint[i]?.let { point.copy(rr = it) } ?: point }
    }

    /**
     * Collects the RR of points a filter drops, for the next point it keeps ([into]): a dropped
     * fix still timed its beats, they belong to the next kept point.
     */
    class Carry {
        private val pending = ArrayList<Int>()

        /** [point] is dropped: its beats wait. */
        fun drop(point: TrackPoint) {
            point.rr?.let { pending += it }
        }

        /** [point] is kept: the waiting beats go first in it. */
        fun into(point: TrackPoint): TrackPoint {
            if (pending.isEmpty()) return point
            val merged = pending + point.rr.orEmpty()
            pending.clear()
            return point.copy(rr = merged)
        }

        /** Beats still waiting at the end go into the last kept point of [points]. */
        fun closeInto(points: MutableList<TrackPoint>) {
            if (pending.isEmpty() || points.isEmpty()) return
            val last = points.last()
            points[points.lastIndex] = last.copy(rr = last.rr.orEmpty() + pending)
            pending.clear()
        }
    }

    /** Binary search: the index of the first point with a timestamp ≥ [time]; null after the last. */
    private fun firstAtOrAfter(points: List<TrackPoint>, time: Long): Int? {
        var low = 0
        var high = points.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (points[mid].timestamp < time) low = mid + 1 else high = mid
        }
        return low.takeIf { it < points.size }
    }
}

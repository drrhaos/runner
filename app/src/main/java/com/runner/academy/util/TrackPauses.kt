package com.runner.academy.util

import com.runner.academy.data.PauseInterval
import com.runner.academy.data.PauseKind
import com.runner.academy.data.TrackPoint

/** Reads the pause intervals of a saved track ([com.runner.academy.data.TrackData.pauses]). */
object TrackPauses {

    /**
     * Time of [from]..[to] (wall-clock ms) that falls inside pauses of any kind, overlapping
     * pauses (a manual one on top of an auto-pause) counted once. Null pauses (an older track)
     * = no pauses; a reversed span overlaps nothing.
     */
    fun overlapMs(pauses: List<PauseInterval>?, from: Long, to: Long): Long {
        if (pauses.isNullOrEmpty() || to <= from) return 0L
        // The union of the pauses clipped to the span, swept in start order
        var total = 0L
        var coveredTo = from
        for (pause in pauses.sortedBy { it.start }) {
            val start = maxOf(pause.start, coveredTo)
            val end = minOf(pause.end, to)
            if (end > start) {
                total += end - start
                coveredTo = end
            }
        }
        return total
    }

    /** True when [timeMs] falls strictly inside a pause of any kind (its ends are not). */
    fun isInside(pauses: List<PauseInterval>?, timeMs: Long): Boolean =
        pauses.orEmpty().any { timeMs > it.start && timeMs < it.end }

    /** Sum of the intervals of [kind]. */
    fun totalMs(pauses: List<PauseInterval>?, kind: PauseKind): Long =
        pauses.orEmpty().filter { it.kind == kind }.sumOf { (it.end - it.start).coerceAtLeast(0L) }

    /**
     * The average of a per-point [value] over moving time: each pair's later value weighs the
     * pair's time minus its overlap with [pauses]; pairs where either point has no positive
     * value are skipped. Null under [minMovingMs] of such time.
     */
    fun movingAverage(
        points: List<TrackPoint>,
        pauses: List<PauseInterval>?,
        minMovingMs: Long,
        value: (TrackPoint) -> Float?
    ): Float? {
        var weighted = 0.0
        var movingMs = 0L
        for (i in 1 until points.size) {
            val p = points[i - 1]
            val q = points[i]
            if (value(p) == null) continue
            val v = value(q)?.takeIf { it.isFinite() && it > 0f } ?: continue
            val pairMovingMs = (q.timestamp - p.timestamp - overlapMs(pauses, p.timestamp, q.timestamp)).coerceAtLeast(0L)
            weighted += v.toDouble() * pairMovingMs
            movingMs += pairMovingMs
        }
        if (movingMs < minMovingMs) return null
        return (weighted / movingMs).toFloat()
    }
}

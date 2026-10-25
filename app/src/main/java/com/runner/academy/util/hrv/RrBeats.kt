package com.runner.academy.util.hrv

import com.runner.academy.data.PauseInterval
import com.runner.academy.data.TrackPoint
import com.runner.academy.util.TrackPauses
import kotlin.math.abs

/** One RR interval of a track: when it ended (epoch ms), how long it was, whether it looks wrong. */
data class RrBeat(val endMs: Long, val intervalMs: Int, val artifact: Boolean = false)

/** The timed beats of a track ([TrackPoint.rr]), as the HRV analysis reads them. */
object RrBeats {

    /** Neighbours on each side the local median is taken over. */
    private const val MEDIAN_HALF_WINDOW = 5

    /** Farther than this share from the local median is an artifact (a missed or extra beat). */
    private const val ARTIFACT_DEVIATION = 0.20

    /**
     * The beats of [points] in order. A point's beats came since the previous one, oldest first:
     * the last ended at the point's time, each earlier one where the next began. Beats that
     * ended inside one of [pauses] are left out; the rest are marked [RrBeat.artifact] when
     * off their local median by more than [ARTIFACT_DEVIATION].
     */
    fun of(points: List<TrackPoint>, pauses: List<PauseInterval>?): List<RrBeat> {
        val timed = ArrayList<RrBeat>()
        for (point in points) {
            val rr = point.rr ?: continue
            var end = point.timestamp - rr.sum()
            for (ms in rr) {
                end += ms
                if (TrackPauses.overlapMs(pauses, end - 1, end) == 0L) timed += RrBeat(end, ms)
            }
        }
        // A point that came late may lay its beats over the previous point's: time order first
        return markArtifacts(timed.sortedBy { it.endMs })
    }

    private fun markArtifacts(beats: List<RrBeat>): List<RrBeat> = beats.mapIndexed { i, beat ->
        val from = (i - MEDIAN_HALF_WINDOW).coerceAtLeast(0)
        val to = (i + MEDIAN_HALF_WINDOW).coerceAtMost(beats.lastIndex)
        val median = beats.subList(from, to + 1).map { it.intervalMs }.sorted().let { it[it.size / 2] }
        beat.copy(artifact = abs(beat.intervalMs - median) > ARTIFACT_DEVIATION * median)
    }
}

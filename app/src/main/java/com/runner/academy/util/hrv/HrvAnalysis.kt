package com.runner.academy.util.hrv

import com.runner.academy.data.PauseInterval
import com.runner.academy.data.TrackPoint
import com.runner.academy.util.SpeedPaceCalculator
import com.runner.academy.util.TrackGeometry
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Heart rate variability of a track from its RR intervals, computed when the details are read
 * (no column): an estimate, not a medical value.
 *
 * @param artifactShare the share of beats marked as artifacts ([RrBeats]).
 * @param rmssdMs RMSSD over the first [RMSSD_SPAN_MS] of clean beats; null under [MIN_RMSSD_MS] of them.
 * @param alpha1 DFA α1 over windows of [WINDOW_MS] every [STEP_MS], in time order.
 * @param threshold where α1 first fell through [THRESHOLD_ALPHA1]: an estimate of the aerobic threshold.
 */
data class HrvAnalysis(
    val artifactShare: Float,
    val rmssdMs: Double?,
    val alpha1: List<Alpha1Window>,
    val threshold: Threshold?
) {
    /** At most [MAX_ARTIFACT_SHARE] artifacts: the metrics can be trusted as estimates. */
    val reliable: Boolean get() = artifactShare <= MAX_ARTIFACT_SHARE

    /**
     * One window of α1.
     *
     * @param timeMs the window's middle (epoch ms).
     * @param bpm the heart rate of its clean beats.
     * @param paceMinPerKm the track's pace over it; null when it hardly moved (an indoor track).
     */
    data class Alpha1Window(val timeMs: Long, val alpha1: Double, val bpm: Int, val paceMinPerKm: Float?)

    /** The heart rate and pace where α1 crossed [THRESHOLD_ALPHA1], between two windows. */
    data class Threshold(val bpm: Int, val paceMinPerKm: Float?)

    companion object {
        const val MAX_ARTIFACT_SHARE = 0.05f
        const val THRESHOLD_ALPHA1 = 0.75
        const val WINDOW_MS = 120_000L
        const val STEP_MS = 30_000L
        const val RMSSD_SPAN_MS = 300_000L
        const val MIN_RMSSD_MS = 120_000L

        /** A wait between two beats longer than the second beat plus this is a break in the series. */
        private const val GAP_MS = 3_000L

        /** Under this many metres in a window there is no pace. */
        private const val MIN_WINDOW_METERS = 50.0

        /** Null without RR intervals, or with too few for any metric. */
        fun of(points: List<TrackPoint>, pauses: List<PauseInterval>?): HrvAnalysis? {
            if (points.isEmpty()) return null
            // Beats before the first fix (waiting for GPS) are no running
            val start = points.first().timestamp
            val beats = RrBeats.of(points, pauses).filter { it.endMs >= start }
            if (beats.size < Dfa.MIN_BEATS) return null
            val rmssd = rmssd(beats)
            val windows = alpha1Windows(beats, points)
            if (rmssd == null && windows.isEmpty()) return null
            return HrvAnalysis(
                artifactShare = beats.count { it.artifact }.toFloat() / beats.size,
                rmssdMs = rmssd,
                alpha1 = windows,
                threshold = threshold(windows)
            )
        }

        private fun isGap(previous: RrBeat, beat: RrBeat): Boolean = beat.endMs - previous.endMs > beat.intervalMs + GAP_MS

        /** Root mean square of successive differences of neighbouring clean beats, from the start. */
        private fun rmssd(beats: List<RrBeat>): Double? {
            var squares = 0.0
            var pairs = 0
            var spanMs = 0L
            for (i in 1 until beats.size) {
                if (spanMs >= RMSSD_SPAN_MS) break
                val previous = beats[i - 1]
                val beat = beats[i]
                spanMs += beat.intervalMs
                if (previous.artifact || beat.artifact || isGap(previous, beat)) continue
                val diff = (beat.intervalMs - previous.intervalMs).toDouble()
                squares += diff * diff
                pairs++
            }
            if (spanMs < MIN_RMSSD_MS || pairs == 0) return null
            return sqrt(squares / pairs)
        }

        /**
         * α1 of each window that holds enough beats, no break and at most [MAX_ARTIFACT_SHARE]
         * artifacts; computed on its clean beats.
         */
        private fun alpha1Windows(beats: List<RrBeat>, points: List<TrackPoint>): List<Alpha1Window> {
            val distance = CumulativeDistance(points)
            val windows = ArrayList<Alpha1Window>()
            var from = beats.first().endMs
            var first = 0
            while (from + WINDOW_MS <= beats.last().endMs) {
                val to = from + WINDOW_MS
                while (first < beats.size && beats[first].endMs < from) first++
                var last = first
                while (last < beats.size && beats[last].endMs < to) last++
                val inWindow = beats.subList(first, last)
                windowOf(inWindow, from, to, distance)?.let { windows += it }
                from += STEP_MS
            }
            return windows
        }

        private fun windowOf(beats: List<RrBeat>, from: Long, to: Long, distance: CumulativeDistance): Alpha1Window? {
            if (beats.size < Dfa.MIN_BEATS) return null
            if ((1 until beats.size).any { isGap(beats[it - 1], beats[it]) }) return null
            val clean = beats.filterNot { it.artifact }
            if (beats.size - clean.size > MAX_ARTIFACT_SHARE * beats.size) return null
            val rr = clean.map { it.intervalMs.toDouble() }
            val alpha1 = Dfa.alpha1(rr) ?: return null
            val meters = distance.at(to) - distance.at(from)
            return Alpha1Window(
                timeMs = (from + to) / 2,
                alpha1 = alpha1,
                bpm = (60_000.0 / rr.average()).roundToInt(),
                paceMinPerKm = if (meters < MIN_WINDOW_METERS) null else SpeedPaceCalculator.segmentPace((to - from) / 1000.0, meters)
            )
        }

        /**
         * Between a window at or above [THRESHOLD_ALPHA1] and the next one, [STEP_MS] later, below
         * it; the first such pair. Windows left out between two (a break, artifacts) are no pair.
         */
        private fun threshold(windows: List<Alpha1Window>): Threshold? {
            for (i in 1 until windows.size) {
                val above = windows[i - 1]
                val below = windows[i]
                if (below.timeMs - above.timeMs > STEP_MS) continue
                if (above.alpha1 < THRESHOLD_ALPHA1 || below.alpha1 >= THRESHOLD_ALPHA1) continue
                val f = (above.alpha1 - THRESHOLD_ALPHA1) / (above.alpha1 - below.alpha1)
                fun lerp(a: Double, b: Double) = a + f * (b - a)
                val pace = above.paceMinPerKm?.let { a ->
                    below.paceMinPerKm?.let { b -> lerp(a.toDouble(), b.toDouble()).toFloat() }
                }
                return Threshold(lerp(above.bpm.toDouble(), below.bpm.toDouble()).roundToInt(), pace)
            }
            return null
        }
    }

    /** Metres of the track run by a given time: the distance up to the last point at or before it. */
    private class CumulativeDistance(private val points: List<TrackPoint>) {
        private val meters = DoubleArray(points.size).also { m ->
            for (i in 1 until points.size) {
                val step = TrackGeometry.stepDistanceMeters(points[i - 1], points[i]).toDouble()
                m[i] = m[i - 1] + (step.takeIf { it.isFinite() && it > 0.0 } ?: 0.0)
            }
        }

        fun at(time: Long): Double {
            var low = 0
            var high = points.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (points[mid].timestamp <= time) low = mid + 1 else high = mid
            }
            return if (low == 0) 0.0 else meters[low - 1]
        }
    }
}

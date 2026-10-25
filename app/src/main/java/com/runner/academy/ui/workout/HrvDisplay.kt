package com.runner.academy.ui.workout

import com.runner.academy.util.hrv.HrvAnalysis
import kotlin.math.roundToInt

/** The "HRV · beta" card of the details, from the track's [HrvAnalysis] when the details are read. */
sealed interface HrvDisplay {

    /** No RR intervals, or too few: no card. */
    data object None : HrvDisplay

    /**
     * @param rmssdMs RMSSD of the first minutes, whole ms; null when too short.
     * @param threshold where α1 fell through 0.75; null when it never did.
     * @param artifactPercent whole percent of artifact beats.
     * @param reliable at most 5 % artifacts; otherwise the metrics are marked unreliable.
     * @param alpha1 the α1 chart, in time order.
     */
    data class Value(
        val rmssdMs: Int?,
        val threshold: HrvAnalysis.Threshold?,
        val artifactPercent: Int,
        val reliable: Boolean,
        val alpha1: List<Alpha1Point>
    ) : HrvDisplay

    /** One point of the α1 chart: [minutes] from the start of the track. */
    data class Alpha1Point(val minutes: Float, val alpha1: Float)

    companion object {
        fun of(analysis: HrvAnalysis?, trackStartMs: Long): HrvDisplay {
            if (analysis == null) return None
            return Value(
                rmssdMs = analysis.rmssdMs?.roundToInt(),
                threshold = analysis.threshold,
                artifactPercent = (analysis.artifactShare * 100).roundToInt(),
                reliable = analysis.reliable,
                alpha1 = analysis.alpha1.map { Alpha1Point((it.timeMs - trackStartMs) / 60_000f, it.alpha1.toFloat()) }
            )
        }
    }
}

package com.runner.academy.util.hrv

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Detrended fluctuation analysis of RR intervals, the short-term exponent α1 (box sizes 4..16
 * beats), from its public description: the series minus its mean is summed up, cut into boxes
 * of n beats, each box loses its least-squares line, and α1 is the slope of log F(n) over log n,
 * F(n) being the root mean square of what is left.
 */
object Dfa {

    private const val MIN_BOX = 4
    private const val MAX_BOX = 16

    /** Fewer beats than this give too few boxes of the largest size. */
    const val MIN_BEATS = 50

    /** α1 of [rr] (ms, in order, artifacts already out); null under [MIN_BEATS] or a flat series. */
    fun alpha1(rr: List<Double>): Double? {
        if (rr.size < MIN_BEATS) return null
        val mean = rr.average()
        val profile = DoubleArray(rr.size)
        var sum = 0.0
        rr.forEachIndexed { i, value ->
            sum += value - mean
            profile[i] = sum
        }
        val logN = ArrayList<Double>()
        val logF = ArrayList<Double>()
        for (n in MIN_BOX..MAX_BOX) {
            val f = fluctuation(profile, n)
            if (f <= 0.0) return null
            logN += log10(n.toDouble())
            logF += log10(f)
        }
        return slope(logN, logF)
    }

    /** F(n): the root mean square of the profile around each box's own line, boxes from the start. */
    private fun fluctuation(profile: DoubleArray, n: Int): Double {
        val boxes = profile.size / n
        var squares = 0.0
        // x = 0..n-1 in every box: its sums are the same
        val sx = n * (n - 1) / 2.0
        val sxx = (n - 1) * n * (2 * n - 1) / 6.0
        val denominator = n * sxx - sx * sx
        for (b in 0 until boxes) {
            val from = b * n
            var sy = 0.0
            var sxy = 0.0
            for (x in 0 until n) {
                val y = profile[from + x]
                sy += y
                sxy += x * y
            }
            val k = (n * sxy - sx * sy) / denominator
            val c = (sy - k * sx) / n
            for (x in 0 until n) {
                val residual = profile[from + x] - (k * x + c)
                squares += residual * residual
            }
        }
        return sqrt(squares / (boxes * n))
    }

    private fun slope(xs: List<Double>, ys: List<Double>): Double {
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in xs.indices) {
            num += (xs[i] - mx) * (ys[i] - my)
            den += (xs[i] - mx) * (xs[i] - mx)
        }
        return num / den
    }
}

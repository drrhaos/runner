package com.runner.academy.util.hrv

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Synthetic RR series (ms) with a known structure, for the HRV tests. Seeded: the same every run. */
object SyntheticRr {

    /** Uncorrelated beats around [meanMs]: DFA α1 ≈ 0.5. */
    fun whiteNoise(count: Int, meanMs: Double = 600.0, sdMs: Double = 25.0, seed: Int = 1): List<Double> {
        val random = Random(seed)
        return List(count) { meanMs + sdMs * gaussian(random) }
    }

    /** 1/f noise by spectral synthesis (amplitude ∝ f^−½, random phases): DFA α1 ≈ 1.0. */
    fun pinkNoise(count: Int, meanMs: Double = 600.0, sdMs: Double = 25.0, seed: Int = 2): List<Double> {
        val random = Random(seed)
        val raw = DoubleArray(count)
        for (k in 1..count / 2) {
            val amplitude = k.toDouble().pow(-0.5)
            val phase = random.nextDouble() * 2 * PI
            for (i in 0 until count) raw[i] += amplitude * sin(2 * PI * k * i / count + phase)
        }
        return scaled(raw, meanMs, sdMs)
    }

    /** A random walk: DFA α1 ≈ 1.5. */
    fun brownian(count: Int, meanMs: Double = 600.0, sdMs: Double = 25.0, seed: Int = 3): List<Double> {
        val random = Random(seed)
        var level = 0.0
        return scaled(DoubleArray(count) { level += gaussian(random); level }, meanMs, sdMs)
    }

    private fun scaled(raw: DoubleArray, meanMs: Double, sdMs: Double): List<Double> {
        val mean = raw.average()
        val sd = sqrt(raw.sumOf { (it - mean) * (it - mean) } / raw.size)
        return raw.map { meanMs + (it - mean) / sd * sdMs }
    }

    private fun gaussian(random: Random): Double {
        // Box–Muller
        val u = 1.0 - random.nextDouble()
        val v = random.nextDouble()
        return sqrt(-2.0 * ln(u)) * cos(2 * PI * v)
    }
}

package com.runner.academy.util

/**
 * Whether a foot pod's cadence counts strides of one foot rather than steps (the RSC profile
 * allows both): decided once, from the first minutes of running with the pod
 * ([com.runner.academy.sensor.PairedSensor.cadenceDoubled] keeps the answer).
 *
 * Only running counts: some cadence, and the pod's running bit or its speed at least
 * [MIN_RUN_SPEED_MPS] (above a brisk walk, whose 110–125 steps/min would pass for strides).
 * After [MIN_SAMPLES] such readings:
 * - with the phone's step cadence for at least half of them, the median of pod / phone decides:
 *   about ½ is doubled, about 1 is not; anything else (a phone counting badly) falls to
 * - the median pod cadence, also without the phone: running steps are never as slow as
 *   [MAX_STRIDE_CADENCE], strides of one foot never as fast as [MIN_STEP_CADENCE].
 * An unclear median waits for more; after [MAX_SAMPLES] it gives up ([done], [doubled] null).
 *
 * Not thread-safe: use it on one thread.
 */
class CadenceNormalizer {

    private val ratios = mutableListOf<Double>()
    private val cadences = mutableListOf<Int>()

    /** True: the pod counts strides of one foot; false: steps; null while not known. */
    var doubled: Boolean? = null
        private set

    /** Decided, or given up after [MAX_SAMPLES]: further readings change nothing. */
    var done = false
        private set

    /**
     * One pod reading: its raw [cadence], [speedMps] and [running] bit, with the phone's
     * [phoneCadence] (steps/min) if any.
     */
    fun add(cadence: Int, speedMps: Double?, running: Boolean, phoneCadence: Float?) {
        if (done || cadence <= 0 || !(running || (speedMps ?: 0.0) >= MIN_RUN_SPEED_MPS)) return
        cadences += cadence
        if (phoneCadence != null && phoneCadence > 0f) ratios += cadence / phoneCadence.toDouble()
        if (cadences.size < MIN_SAMPLES) return
        val byPhone = if (ratios.size * 2 >= cadences.size) byRatio(median(ratios)) else null
        doubled = byPhone ?: byRange(median(cadences.map { it.toDouble() }))
        done = doubled != null || cadences.size >= MAX_SAMPLES
    }

    private fun byRatio(ratio: Double): Boolean? = when (ratio) {
        in HALF_RATIO -> true
        in SAME_RATIO -> false
        else -> null
    }

    private fun byRange(cadence: Double): Boolean? = when {
        cadence <= MAX_STRIDE_CADENCE -> true
        cadence >= MIN_STEP_CADENCE -> false
        else -> null
    }

    private fun median(values: List<Double>): Double = values.sorted().let { it[it.size / 2] }

    companion object {
        /** Running readings before a decision: about a minute at one packet a second. */
        const val MIN_SAMPLES = 60

        /** The first minutes of running: no clear answer by then, none at all. */
        const val MAX_SAMPLES = 300

        /** 8:20 min/km, uncalibrated. */
        const val MIN_RUN_SPEED_MPS = 2.0
        const val MAX_STRIDE_CADENCE = 120.0
        const val MIN_STEP_CADENCE = 140.0
        private val HALF_RATIO = 0.4..0.6
        private val SAME_RATIO = 0.85..1.15

        /** The pod's raw [cadence] in steps per minute. */
        fun stepsPerMinute(cadence: Int, doubled: Boolean?): Int = if (doubled == true) cadence * 2 else cadence
    }
}

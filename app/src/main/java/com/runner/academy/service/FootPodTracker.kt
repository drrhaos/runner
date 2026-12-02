package com.runner.academy.service

import android.os.SystemClock
import com.runner.academy.sensor.FootPodSample
import com.runner.academy.sensor.FootPodSensor
import com.runner.academy.sensor.SensorLease
import com.runner.academy.util.CadenceNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The foot pod during a workout, like [HeartRateTracker]: [start] takes the sensor lease
 * `"workout"` and keeps the last [HISTORY_NANOS] of readings; each GPS fix takes [at] its own
 * time (the point's `cadence`, `step_m`, `pod_mps`, `pod_m`), the pace and the auto-pause use
 * [isFresh] and [latest].
 *
 * - The pod's distance (`pod_m`) is its raw speed over time since [start]: still while
 *   [pause]d, and a silence of the pod longer than [MAX_SAMPLE_GAP_S] adds only that much.
 * - The cadence is in steps: a pod known to count strides of one foot ([cadenceDoubled]) is
 *   doubled. Unknown (null), a [CadenceNormalizer] looks for it against [phoneCadence] and
 *   hands the answer to [onCadenceDoubled] to keep.
 *
 * Samples are collected on [scope]; accessors are synchronised so any thread may read.
 */
class FootPodTracker(
    private val sensor: FootPodSensor,
    private var cadenceDoubled: Boolean?,
    private val phoneCadence: () -> Float?,
    private val onCadenceDoubled: (Boolean) -> Unit,
    private val clockNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val scope: CoroutineScope
) {

    /** What a fix takes: steps/min, metres per step, raw m/s, raw metres since the start. */
    data class Reading(val cadence: Float?, val stepM: Float?, val speedMps: Float?, val podM: Float?)

    private class Kept(val sample: FootPodSample, val podM: Double)

    private val history = ArrayDeque<Kept>()
    private var podM = 0.0
    private var paused = false
    private var normalizer: CadenceNormalizer? = null
    private var lease: SensorLease? = null
    private var collecting: Job? = null

    @get:Synchronized
    val isRunning: Boolean
        get() = lease != null

    /** [initialPodM]: the distance a restored run had at its last point, to go on from. */
    @Synchronized
    fun start(initialPodM: Double = 0.0) {
        if (lease != null) return
        podM = initialPodM
        normalizer = if (cadenceDoubled == null) CadenceNormalizer() else null
        lease = sensor.acquire(LEASE_OWNER)
        collecting = scope.launch {
            sensor.samples.collect { sample ->
                // Outside the lock: the phone's cadence and the store are other objects' business
                val phone = phoneCadence()
                val learned = synchronized(this@FootPodTracker) { if (lease != null) add(sample, phone) else null }
                learned?.let(onCadenceDoubled)
            }
        }
    }

    /** Gives the lease back and forgets the readings. */
    @Synchronized
    fun stop() {
        collecting?.cancel()
        collecting = null
        lease?.release()
        lease = null
        history.clear()
        podM = 0.0
        paused = false
    }

    /** The pod's distance stops while paused; the readings go on (the connection is kept). */
    @Synchronized
    fun pause() {
        paused = true
    }

    @Synchronized
    fun resume() {
        paused = false
    }

    /** @return the cadence doubling when this sample decided it. */
    private fun add(sample: FootPodSample, phone: Float?): Boolean? {
        val previous = history.lastOrNull()?.sample
        if (previous != null && sample.elapsedNanos < previous.elapsedNanos) return null
        if (previous != null && !paused) {
            val gapS = ((sample.elapsedNanos - previous.elapsedNanos) / 1e9).coerceAtMost(MAX_SAMPLE_GAP_S)
            podM += (previous.speedMps ?: 0.0) * gapS
        }
        history.addLast(Kept(sample, podM))
        while (sample.elapsedNanos - history.first().sample.elapsedNanos > HISTORY_NANOS) history.removeFirst()
        return learnDoubling(sample, phone)
    }

    private fun learnDoubling(sample: FootPodSample, phone: Float?): Boolean? {
        val n = normalizer ?: return null
        n.add(sample.cadence ?: 0, sample.speedMps, sample.running, phone)
        if (!n.done) return null
        normalizer = null
        return n.doubled?.also { cadenceDoubled = it }
    }

    /**
     * The reading at [elapsedNanos] (a fix's time): the newest in `[t − 5 s, t]`, else the
     * oldest in `(t, t + 1 s]`, like the heart rate; null without one.
     */
    @Synchronized
    fun at(elapsedNanos: Long): Reading? {
        val kept = history.lastOrNull { it.sample.elapsedNanos <= elapsedNanos && elapsedNanos - it.sample.elapsedNanos <= BEFORE_NANOS }
            ?: history.firstOrNull { it.sample.elapsedNanos > elapsedNanos && it.sample.elapsedNanos - elapsedNanos <= AFTER_NANOS }
            ?: return null
        val s = kept.sample
        return Reading(
            cadence = s.cadence?.let { CadenceNormalizer.stepsPerMinute(it, cadenceDoubled).toFloat() },
            stepM = s.stepM?.toFloat(),
            speedMps = s.speedMps?.toFloat(),
            podM = kept.podM.toFloat()
        )
    }

    /** A reading came in the last 5 s: the pod, not the phone, has the pace and the cadence. */
    @Synchronized
    fun isFresh(nowNanos: Long = clockNanos()): Boolean =
        history.lastOrNull()?.let { nowNanos - it.sample.elapsedNanos <= BEFORE_NANOS } == true

    /** The newest reading while [isFresh]: its time, raw speed and cadence in steps/min; null otherwise. */
    @Synchronized
    fun latest(nowNanos: Long = clockNanos()): Latest? {
        if (!isFresh(nowNanos)) return null
        val s = history.last().sample
        return Latest(s.elapsedNanos, s.speedMps ?: return null, s.cadence?.let { CadenceNormalizer.stepsPerMinute(it, cadenceDoubled).toFloat() })
    }

    data class Latest(val elapsedNanos: Long, val speedMps: Double, val cadence: Float?)

    companion object {
        const val LEASE_OWNER = "workout"

        /** A pod silent longer than this adds no distance for the rest of the silence. */
        const val MAX_SAMPLE_GAP_S = 5.0

        const val HISTORY_NANOS = 120_000_000_000L
        const val BEFORE_NANOS = 5_000_000_000L
        const val AFTER_NANOS = 1_000_000_000L
    }
}

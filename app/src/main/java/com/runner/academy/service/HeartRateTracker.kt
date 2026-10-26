package com.runner.academy.service

import android.os.SystemClock
import com.runner.academy.sensor.HeartRateDisplay
import com.runner.academy.sensor.HeartRateSample
import com.runner.academy.sensor.HeartRateSensor
import com.runner.academy.sensor.SensorLease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The heart rate during a workout, like [BarometerTracker]: [start] takes the sensor lease
 * `"workout"` and keeps the samples in a [HeartRateHistory]; each GPS fix takes [bpmAt] its own
 * time (the point's `hr`), the tile shows [display] once a second.
 *
 * Lifecycle: [start] → [stop]. A pause keeps the connection (the history goes on, no points are
 * made). The service knows nothing about Bluetooth: the lease keeps the sensor connected, the
 * sensor follows the paired device itself.
 *
 * Samples are collected on [scope]; accessors are synchronised so any thread may read.
 */
class HeartRateTracker(
    private val sensor: HeartRateSensor,
    private val clockNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val scope: CoroutineScope
) {

    private val history = HeartRateHistory()
    private var lease: SensorLease? = null
    private var collecting: Job? = null

    @get:Synchronized
    val isRunning: Boolean
        get() = lease != null

    @Synchronized
    fun start() {
        if (lease != null) return
        lease = sensor.acquire(LEASE_OWNER)
        collecting = scope.launch {
            sensor.samples.collect { sample ->
                synchronized(this@HeartRateTracker) {
                    if (lease != null) {
                        history.add(sample)
                        if (sample.rrMs.isNotEmpty() || sample.rrDropped > 0) keepWaiting(sample)
                        if (sample.bpm != null) {
                            lastValidNanos = maxOf(lastValidNanos ?: sample.elapsedNanos, sample.elapsedNanos)
                        }
                    }
                }
            }
        }
    }

    /** Gives the lease back and forgets the samples. */
    @Synchronized
    fun stop() {
        collecting?.cancel()
        collecting = null
        lease?.release()
        lease = null
        history.clear()
        waitingRr.clear()
        droppedWaiting = 0
        lastValidNanos = null
    }

    /** Samples with RR intervals no fix has taken yet, in arrival order, at most [MAX_WAITING_RR]. */
    private val waitingRr = ArrayDeque<HeartRateSample>()

    /** RR intervals of samples pushed out of [waitingRr] since the last [takeRr]. */
    private var droppedWaiting = 0

    private fun keepWaiting(sample: HeartRateSample) {
        waitingRr.addLast(sample)
        if (waitingRr.size > MAX_WAITING_RR) {
            val oldest = waitingRr.removeFirst()
            droppedWaiting += oldest.rrMs.size + oldest.rrDropped
        }
    }

    /**
     * The RR intervals for a fix at [elapsedNanos] (the point's `rr`): those of the samples up
     * to that time no fix took before, and how many intervals were not kept since. Over
     * [MAX_WAITING_RR] the oldest go (a long pause: no point to put them in), counted as dropped.
     */
    @Synchronized
    fun takeRr(elapsedNanos: Long): RrTake {
        val intervals = ArrayList<Int>()
        var dropped = droppedWaiting
        droppedWaiting = 0
        while (waitingRr.isNotEmpty() && waitingRr.first().elapsedNanos <= elapsedNanos) {
            val sample = waitingRr.removeFirst()
            intervals += sample.rrMs
            dropped += sample.rrDropped
        }
        val over = intervals.size - MAX_WAITING_RR
        if (over > 0) {
            dropped += over
            intervals.subList(0, over).clear()
        }
        return RrTake(intervals.ifEmpty { null }, dropped)
    }

    /** What [takeRr] gives a fix: its RR intervals (null: none) and the count of those not kept. */
    data class RrTake(val intervals: List<Int>?, val dropped: Int)

    /**
     * The time of the newest valid sample since [start] (kept past the 2-minute history); null
     * before the first one. The voice counts its 30 s from here.
     */
    @get:Synchronized
    var lastValidNanos: Long? = null
        private set

    /** The heart rate at [elapsedNanos] (a fix's `elapsedRealtimeNanos`); null when not running. */
    @Synchronized
    fun bpmAt(elapsedNanos: Long): Int? = history.bpmAt(elapsedNanos)

    /** Under the lease: a link still IDLE is the sensor about to connect ([HeartRateDisplay.ofLeased]). */
    @Synchronized
    fun display(nowNanos: Long = clockNanos()): HeartRateDisplay =
        HeartRateDisplay.ofLeased(history.latest(), sensor.status.value.link, nowNanos)

    companion object {
        const val LEASE_OWNER = "workout"

        /** About an hour of beats: more waiting means a pause, its beats belong to no point. */
        const val MAX_WAITING_RR = 5_000
    }
}

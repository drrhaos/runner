package com.runner.academy.debug

import android.os.SystemClock
import com.runner.academy.sensor.FootPodSample
import com.runner.academy.sensor.FootPodSensor
import com.runner.academy.sensor.HeartRateSample
import com.runner.academy.sensor.HeartRateSensor
import com.runner.academy.sensor.SensorDiagEvent
import com.runner.academy.sensor.SensorFeed
import com.runner.academy.sensor.SensorLease
import com.runner.academy.sensor.SensorLink
import com.runner.academy.sensor.SensorStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The 4-minute script of the simulated device: every state of the heart-rate tile once.
 * - 0:00–1:00 normal; 1:00–1:20 connected but silent (value 5 s, grey to 15 s, then `--`);
 * - 1:20–2:00 normal; 2:00–2:15 no contact (heart rate `--` at once, the pod goes on);
 * - 2:15–3:00 normal; 3:00–3:40 connecting, silent (searching; "lost" after 30 s);
 * - 3:40–4:00 normal ("connected").
 * Normal is a 120–170 bpm sine with a run that speeds up with it: 2.7–3.3 m/s at 160–176
 * steps/min. The pod reads its speed [POD_SPEED_ERROR] low, as an uncalibrated one may.
 */
object SimulatedRunScenario {

    const val CYCLE_MS = 240_000L

    /** The uncalibrated pod's speed over the true one. */
    const val POD_SPEED_ERROR = 0.95

    /** Two waves a cycle. */
    private const val SINE_PERIOD_MS = 120_000.0

    /** The pod's reading: steps per minute, metres per step. */
    data class Pod(val trueSpeedMps: Double, val cadence: Int, val stepM: Double)

    /**
     * @param bpm null with a heart-rate sample is "no contact".
     * @param heartSample a heart-rate sample comes this second.
     * @param pod the pod's reading this second, null when silent.
     */
    data class Step(val link: SensorLink, val bpm: Int?, val heartSample: Boolean, val pod: Pod?)

    fun at(tMs: Long): Step {
        val t = Math.floorMod(tMs, CYCLE_MS)
        return when (t / 1_000L) {
            in 60L until 80L -> Step(SensorLink.CONNECTED, null, heartSample = false, pod = null)
            in 120L until 135L -> Step(SensorLink.CONNECTED, null, heartSample = true, pod = pod(t))
            in 180L until 220L -> Step(SensorLink.CONNECTING, null, heartSample = false, pod = null)
            else -> Step(SensorLink.CONNECTED, (145.0 + 25.0 * wave(t)).roundToInt(), heartSample = true, pod = pod(t))
        }
    }

    private fun pod(tMs: Long): Pod {
        val speed = 3.0 + 0.3 * wave(tMs)
        val cadence = (168.0 + 8.0 * wave(tMs)).roundToInt()
        return Pod(speed, cadence, speed * 60.0 / cadence)
    }

    private fun wave(tMs: Long): Double = sin(2 * PI * tMs / SINE_PERIOD_MS)
}

/**
 * A device without Bluetooth for the debug build ([DebugSensors]): one simulated device paired
 * for the heart rate (with RR) and the foot pod. Plays [SimulatedRunScenario] while either type
 * is leased, from the first lease of the process; idle without a lease, like the real one.
 * Never in release.
 */
class SimulatedDevice(
    private val scope: CoroutineScope,
    private val clockNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val wallMs: () -> Long = System::currentTimeMillis
) {

    private val _status = MutableStateFlow(SensorStatus(SensorLink.IDLE, BATTERY))

    private inner class Feed<T> : SensorFeed<T> {
        override val status: StateFlow<SensorStatus> = _status.asStateFlow()

        val emit = MutableSharedFlow<T>(extraBufferCapacity = BUFFER)
        override val samples: SharedFlow<T> = emit.asSharedFlow()

        override val diagnostics: SharedFlow<SensorDiagEvent> = MutableSharedFlow<SensorDiagEvent>().asSharedFlow()

        override fun acquire(owner: String): SensorLease = this@SimulatedDevice.acquire()
    }

    private val heartFeed = Feed<HeartRateSample>()
    private val podFeed = Feed<FootPodSample>()

    val heartRate: HeartRateSensor = object : HeartRateSensor, SensorFeed<HeartRateSample> by heartFeed {}
    val footPod: FootPodSensor = object : FootPodSensor, SensorFeed<FootPodSample> by podFeed {}

    private var leases = 0
    private var playing: Job? = null

    /** The script's zero: the first lease of the process. */
    private var startedAt: Long? = null

    /** The next beat, ms on the script's clock. */
    private var nextBeatMs = 0L
    private var beatIndex = 0

    @Synchronized
    private fun acquire(): SensorLease {
        if (leases++ == 0) play()
        val released = AtomicBoolean(false)
        return SensorLease {
            if (released.compareAndSet(false, true)) onRelease()
        }
    }

    @Synchronized
    private fun onRelease() {
        if (--leases > 0) return
        playing?.cancel()
        playing = null
        _status.value = SensorStatus(SensorLink.IDLE, BATTERY, _status.value.lastSeenAt)
    }

    private fun play() {
        val zero = startedAt ?: clockNanos().also { startedAt = it }
        playing = scope.launch {
            while (isActive) {
                val now = clockNanos()
                val tMs = (now - zero) / 1_000_000L
                val step = SimulatedRunScenario.at(tMs)
                val sent = step.heartSample || step.pod != null
                _status.value = SensorStatus(step.link, BATTERY, if (sent) wallMs() else _status.value.lastSeenAt)
                if (step.heartSample) heartFeed.emit.tryEmit(HeartRateSample(now, step.bpm, rrMs = beatsUntil(tMs, step.bpm)))
                step.pod?.let { podFeed.emit.tryEmit(podSample(now, it)) }
                delay(TICK_MS)
            }
        }
    }

    /** The beats since the last sample at [bpm] with a little variability; none without contact. */
    private fun beatsUntil(tMs: Long, bpm: Int?): List<Int> {
        if (bpm == null) {
            nextBeatMs = tMs
            return emptyList()
        }
        if (nextBeatMs < tMs - MAX_CATCH_UP_MS) nextBeatMs = tMs
        val beats = mutableListOf<Int>()
        while (nextBeatMs <= tMs) {
            val rr = (60_000.0 / bpm + RR_JITTER_MS * sin(beatIndex++ * 2.4)).roundToInt()
            beats += rr
            nextBeatMs += rr
        }
        return beats
    }

    private fun podSample(now: Long, pod: SimulatedRunScenario.Pod) = FootPodSample(
        elapsedNanos = now,
        speedMps = pod.trueSpeedMps * SimulatedRunScenario.POD_SPEED_ERROR,
        cadence = pod.cadence,
        stepM = pod.stepM,
        running = true
    )

    private companion object {
        const val TICK_MS = 1_000L
        const val BATTERY = 87
        const val BUFFER = 64
        const val RR_JITTER_MS = 15.0

        /** After a silent stretch the beats start again from now, not all at once. */
        const val MAX_CATCH_UP_MS = 2_000L
    }
}

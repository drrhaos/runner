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

    const val BATTERY_PERCENT = 87

    /** Two waves a cycle. */
    private const val SINE_PERIOD_MS = 120_000.0

    /** The pod's reading: steps per minute, metres per step. */
    data class Pod(val trueSpeedMps: Double, val cadence: Int, val stepM: Double) {
        /** What the uncalibrated pod sends. */
        val podSpeedMps: Double get() = trueSpeedMps * POD_SPEED_ERROR
    }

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
            else -> Step(SensorLink.CONNECTED, bpm(t), heartSample = true, pod = pod(t))
        }
    }

    /** The heart rate of a normal stretch. */
    fun bpm(tMs: Long): Int = (145.0 + 25.0 * wave(tMs)).roundToInt()

    /** The pod's reading of a normal stretch. */
    fun pod(tMs: Long): Pod {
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

    private val _status = MutableStateFlow(SensorStatus(SensorLink.IDLE, SimulatedRunScenario.BATTERY_PERCENT))

    private inner class Feed<T> : SensorFeed<T> {
        override val status: StateFlow<SensorStatus> = _status.asStateFlow()

        val out = MutableSharedFlow<T>(extraBufferCapacity = BUFFER)
        override val samples: SharedFlow<T> = out.asSharedFlow()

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

    private val beats = BeatClock()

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
        _status.value = SensorStatus(SensorLink.IDLE, SimulatedRunScenario.BATTERY_PERCENT, _status.value.lastSeenAt)
    }

    private fun play() {
        val zero = startedAt ?: clockNanos().also { startedAt = it }
        playing = scope.launch {
            while (isActive) {
                // Under the lease lock: a tick racing the last release must not write after IDLE
                synchronized(this@SimulatedDevice) {
                    if (isActive) tick(zero)
                }
                delay(TICK_MS)
            }
        }
    }

    private fun tick(zero: Long) {
        val now = clockNanos()
        val tMs = (now - zero) / 1_000_000L
        val step = SimulatedRunScenario.at(tMs)
        val sent = step.heartSample || step.pod != null
        _status.value = SensorStatus(step.link, SimulatedRunScenario.BATTERY_PERCENT, if (sent) wallMs() else _status.value.lastSeenAt)
        if (step.heartSample) heartFeed.out.tryEmit(HeartRateSample(now, step.bpm, rrMs = beats.beatsUntil(tMs, step.bpm)))
        step.pod?.let { podFeed.out.tryEmit(podSample(now, it)) }
    }

    private fun podSample(now: Long, pod: SimulatedRunScenario.Pod) = FootPodSample(
        elapsedNanos = now,
        speedMps = pod.podSpeedMps,
        cadence = pod.cadence,
        stepM = pod.stepM,
        running = true
    )

    private companion object {
        const val TICK_MS = 1_000L
        const val BUFFER = 64
    }
}

package com.runner.academy.debug

import com.runner.academy.sensor.SensorType
import kotlin.math.roundToInt

/** What the peripheral simulator plays; [types] are the services it offers. */
enum class PeripheralScenario(val types: Set<SensorType>) {
    STEADY(BOTH),
    /** The pod counts strides of one foot: half the cadence. */
    ONE_FOOT(BOTH),
    /** 15 s without skin contact each minute. */
    NO_CONTACT(BOTH),
    /** Offline 20 s each minute: connections dropped, not advertising. */
    DROPOUTS(BOTH),
    HEART_RATE_ONLY(setOf(SensorType.HEART_RATE)),
    FOOT_POD_ONLY(setOf(SensorType.FOOT_POD))
}

private val BOTH = setOf(SensorType.HEART_RATE, SensorType.FOOT_POD)

/**
 * One run of a [PeripheralScenario], ticked once a second: the run of [SimulatedRunScenario]'s
 * normal stretches as notification packets.
 */
class PeripheralScript(private val scenario: PeripheralScenario) {

    /**
     * @param heartRate the Heart Rate Measurement to notify, null for none.
     * @param rsc the RSC Measurement to notify, null for none.
     * @param online false: drop the connections and stop advertising.
     */
    class Tick(val heartRate: ByteArray?, val rsc: ByteArray?, val online: Boolean)

    private val beats = BeatClock()
    private var podDistanceM = 0.0
    private var lastMs: Long? = null
    private var ticks = 0

    fun at(tMs: Long): Tick {
        val sec = Math.floorMod(tMs, MINUTE_MS) / 1_000L
        val dtS = lastMs?.let { (tMs - it) / 1_000.0 } ?: 0.0
        lastMs = tMs
        if (scenario == PeripheralScenario.DROPOUTS && sec >= OFFLINE_FROM_S) {
            beats.beatsUntil(tMs, null)
            return Tick(null, null, online = false)
        }
        val pod = SimulatedRunScenario.pod(tMs)
        podDistanceM += pod.podSpeedMps * dtS
        return Tick(heartRate(tMs, sec), rsc(pod), online = true).also { ticks++ }
    }

    private fun heartRate(tMs: Long, sec: Long): ByteArray? {
        if (SensorType.HEART_RATE !in scenario.types) return null
        val contact = !(scenario == PeripheralScenario.NO_CONTACT && sec in NO_CONTACT_S)
        val bpm = SimulatedRunScenario.bpm(tMs)
        return PeripheralPackets.heartRate(bpm, contact, beats.beatsUntil(tMs, bpm.takeIf { contact }))
    }

    private fun rsc(pod: SimulatedRunScenario.Pod): ByteArray? {
        if (SensorType.FOOT_POD !in scenario.types) return null
        val cadence = if (scenario == PeripheralScenario.ONE_FOOT) (pod.cadence / 2.0).roundToInt() else pod.cadence
        val distance = podDistanceM.takeIf { ticks % DISTANCE_EVERY == 0 }
        return PeripheralPackets.rsc(pod.podSpeedMps, cadence, strideM = pod.stepM * 2, totalDistanceM = distance, running = true)
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val OFFLINE_FROM_S = 40L
        val NO_CONTACT_S = 30L until 45L

        /** The profile sends the total distance every 2–3 s, not in every packet. */
        const val DISTANCE_EVERY = 3
    }
}

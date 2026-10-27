package com.runner.academy.debug

import com.runner.academy.sensor.SensorType
import kotlin.math.roundToInt

/** Encodes the measurements the peripheral simulator sends, as the profiles define them. */
object PeripheralPackets {

    /** Nine RR intervals fill a 20-byte notification after the flags and an 8-bit value. */
    const val MAX_RR = 9

    private const val HR_CONTACT_DETECTED = 0x02
    private const val HR_CONTACT_SUPPORTED = 0x04
    private const val HR_RR = 0x10
    private const val RSC_STRIDE = 0x01
    private const val RSC_DISTANCE = 0x02
    private const val RSC_RUNNING = 0x04

    /** Heart Rate Measurement `0x2A37`: an 8-bit [bpm], the contact bits, the newest [rrMs]. */
    fun heartRate(bpm: Int, contact: Boolean, rrMs: List<Int>): ByteArray {
        val rr = rrMs.takeLast(MAX_RR)
        var flags = HR_CONTACT_SUPPORTED
        if (contact) flags = flags or HR_CONTACT_DETECTED
        if (rr.isNotEmpty()) flags = flags or HR_RR
        val out = mutableListOf(flags, bpm.coerceIn(0, 255))
        rr.forEach { out.u16((it * 1024 / 1000.0).roundToInt()) }
        return out.bytes()
    }

    /** RSC Measurement `0x2A53`: speed, cadence as given, the stride and total distance when known. */
    fun rsc(speedMps: Double, cadence: Int, strideM: Double?, totalDistanceM: Double?, running: Boolean): ByteArray {
        var flags = 0
        if (strideM != null) flags = flags or RSC_STRIDE
        if (totalDistanceM != null) flags = flags or RSC_DISTANCE
        if (running) flags = flags or RSC_RUNNING
        val out = mutableListOf(flags)
        out.u16((speedMps * 256).roundToInt())
        out += cadence.coerceIn(0, 255)
        strideM?.let { out.u16((it * 100).roundToInt()) }
        totalDistanceM?.let { d ->
            val dm = (d * 10).toLong()
            out.u16((dm and 0xFFFF).toInt())
            out.u16((dm shr 16 and 0xFFFF).toInt())
        }
        return out.bytes()
    }

    private fun MutableList<Int>.u16(value: Int) {
        add(value and 0xFF)
        add(value shr 8 and 0xFF)
    }

    private fun List<Int>.bytes() = ByteArray(size) { this[it].toByte() }
}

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
    private var count = 0

    fun at(tMs: Long): Tick {
        val sec = Math.floorMod(tMs, MINUTE_MS) / 1_000L
        val dtS = lastMs?.let { (tMs - it) / 1_000.0 } ?: 0.0
        lastMs = tMs
        if (scenario == PeripheralScenario.DROPOUTS && sec >= OFFLINE_FROM_S) {
            beats.beatsUntil(tMs, null)
            return Tick(null, null, online = false)
        }
        val pod = SimulatedRunScenario.pod(tMs)
        val podSpeed = pod.trueSpeedMps * SimulatedRunScenario.POD_SPEED_ERROR
        podDistanceM += podSpeed * dtS
        return Tick(heartRate(tMs, sec), rsc(pod, podSpeed), online = true).also { count++ }
    }

    private fun heartRate(tMs: Long, sec: Long): ByteArray? {
        if (SensorType.HEART_RATE !in scenario.types) return null
        val contact = !(scenario == PeripheralScenario.NO_CONTACT && sec in NO_CONTACT_S)
        val bpm = SimulatedRunScenario.bpm(tMs)
        return PeripheralPackets.heartRate(bpm, contact, beats.beatsUntil(tMs, bpm.takeIf { contact }))
    }

    private fun rsc(pod: SimulatedRunScenario.Pod, speed: Double): ByteArray? {
        if (SensorType.FOOT_POD !in scenario.types) return null
        val cadence = if (scenario == PeripheralScenario.ONE_FOOT) (pod.cadence / 2.0).roundToInt() else pod.cadence
        val distance = podDistanceM.takeIf { count % DISTANCE_EVERY == 0 }
        return PeripheralPackets.rsc(speed, cadence, strideM = pod.stepM * 2, totalDistanceM = distance, running = true)
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val OFFLINE_FROM_S = 40L
        val NO_CONTACT_S = 30L until 45L

        /** The profile sends the total distance every 2–3 s, not in every packet. */
        const val DISTANCE_EVERY = 3
    }
}

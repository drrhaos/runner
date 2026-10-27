package com.runner.academy.sensor

import com.runner.academy.util.StrideModel

/**
 * One RSC Measurement notification (characteristic `0x2A53`), as sent.
 *
 * @param cadence per minute as the device counts it: steps, or strides of one foot on some
 *   devices (the profile allows both; see [CadenceNormalizer]).
 * @param strideM the stride (two steps, one foot to the same foot again), null when not sent.
 * @param totalDistanceM the device's own running total, null when not in this packet.
 * @param running the walking/running bit; false also when the device does not tell.
 */
data class RscMeasurement(
    val speedMps: Double,
    val cadence: Int,
    val strideM: Double?,
    val totalDistanceM: Double?,
    val running: Boolean
) {

    /** The reading as a sample at [elapsedNanos], implausible values left out. */
    fun toSample(elapsedNanos: Long): FootPodSample = FootPodSample(
        elapsedNanos = elapsedNanos,
        speedMps = speedMps.takeIf { it in 0.0..MAX_SPEED_MPS },
        cadence = cadence.takeIf { it <= MAX_CADENCE },
        // StrideModel's "stride" is one step
        stepM = strideM?.div(2)?.takeIf { it >= StrideModel.MIN_STRIDE_M && it <= StrideModel.MAX_STRIDE_M },
        running = running
    )

    private companion object {
        /** Faster than any runner: a glitch. */
        const val MAX_SPEED_MPS = 12.0
        const val MAX_CADENCE = 250
    }
}

/** Decodes RSC Measurement (`0x2A53`) packets of the Bluetooth Running Speed and Cadence Service. */
object RscParser {

    private const val FLAG_STRIDE = 0x01
    private const val FLAG_DISTANCE = 0x02
    private const val FLAG_RUNNING = 0x04

    private const val SPEED_UNITS_PER_MPS = 256.0
    private const val STRIDE_UNITS_PER_M = 100.0
    private const val DISTANCE_UNITS_PER_M = 10.0

    /** The measurement in [bytes], or null when the packet is shorter than its flags promise. */
    fun parse(bytes: ByteArray): RscMeasurement? {
        if (bytes.size < 4) return null
        val flags = bytes.u8(0)
        val speed = bytes.u16(1) / SPEED_UNITS_PER_MPS
        val cadence = bytes.u8(3)
        var offset = 4

        var stride: Double? = null
        if (flags and FLAG_STRIDE != 0) {
            if (bytes.size < offset + 2) return null
            stride = bytes.u16(offset) / STRIDE_UNITS_PER_M
            offset += 2
        }

        var distance: Double? = null
        if (flags and FLAG_DISTANCE != 0) {
            if (bytes.size < offset + 4) return null
            distance = bytes.u32(offset) / DISTANCE_UNITS_PER_M
        }

        return RscMeasurement(speed, cadence, stride, distance, running = flags and FLAG_RUNNING != 0)
    }
}

package com.runner.academy.debug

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

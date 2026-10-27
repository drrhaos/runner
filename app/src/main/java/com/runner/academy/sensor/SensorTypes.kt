package com.runner.academy.sensor

/**
 * A kind of external sensor, by the standard measurement its device sends; one paired device
 * per type, one device may serve several types.
 */
enum class SensorType(val measurement: GattCharacteristic) {
    HEART_RATE(GattCharacteristic.HEART_RATE_MEASUREMENT),

    /** A foot pod: Running Speed and Cadence `0x1814`. */
    FOOT_POD(GattCharacteristic.RSC_MEASUREMENT)
}

/** How a sensor is reachable right now. */
enum class SensorLink {
    /** `BLUETOOTH_CONNECT` (31+) is not granted: nothing can be tried. */
    NO_PERMISSION,
    BLUETOOTH_OFF,
    /** Not wanted (no lease or no paired device) or given up (not a heart-rate sensor). */
    IDLE,
    /** A direct connection attempt, its setup, or the pause before the next one. */
    CONNECTING,
    CONNECTED,
    /** The slow background attempt after the direct ones failed (out of range). */
    SEARCHING
}

/**
 * What screens and the service show about a sensor.
 *
 * @param lastSeenAt wall-clock time of the last data from the device, null if never seen.
 */
data class SensorStatus(
    val link: SensorLink,
    val batteryPercent: Int? = null,
    val lastSeenAt: Long? = null
)

/**
 * One heart-rate reading at [elapsedNanos] (`SystemClock.elapsedRealtimeNanos`, the clock of
 * location fixes). [bpm] is null when there is no usable value: no skin contact, 0 or an
 * implausible number (see [HeartRateMeasurement.toSample]).
 *
 * @param rrMs the packet's RR intervals that are kept, oldest first: none without skin contact,
 *   only plausible ones ([com.runner.academy.util.RrIntervals.plausible]).
 * @param rrDropped how many of the packet's RR intervals were not kept (for the diagnostics).
 */
data class HeartRateSample(
    val elapsedNanos: Long,
    val bpm: Int?,
    val rrMs: List<Int> = emptyList(),
    val rrDropped: Int = 0
)

/**
 * One foot-pod reading at [elapsedNanos] (`SystemClock.elapsedRealtimeNanos`), as the device
 * measures it: neither the cadence doubling nor the calibration is applied yet. A null field
 * was not sent or not plausible (see [RscMeasurement.toSample]).
 *
 * @param speedMps the device's own, uncalibrated speed.
 * @param cadence per minute as the device counts it ([RscMeasurement.cadence]).
 * @param stepM metres per step: half the stride the device sends.
 * @param running the device says running; false also when it does not tell.
 */
data class FootPodSample(
    val elapsedNanos: Long,
    val speedMps: Double?,
    val cadence: Int?,
    val stepM: Double?,
    val running: Boolean = false
)

/**
 * A sensor-link event for the diagnostics log (`{"sensor":"hr","event":..,"status":..}`).
 *
 * @param value the GATT status for [Kind.DISCONNECTED]/[Kind.GATT_ERROR], percent for
 *   [Kind.BATTERY], dBm for [Kind.RSSI], else null.
 */
data class SensorDiagEvent(val kind: Kind, val value: Int? = null) {

    enum class Kind(val wireName: String) {
        CONNECTING("connecting"),
        CONNECTED("connected"),
        DISCONNECTED("disconnected"),
        GATT_ERROR("gatt_error"),
        AUTO_CONNECT("auto_connect"),
        BT_OFF("bt_off"),
        BT_ON("bt_on"),
        BATTERY("battery"),
        SILENCE("silence"),
        RSSI("rssi")
    }
}

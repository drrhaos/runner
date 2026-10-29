package com.runner.academy.sensor

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The check before pairing, on the BLE thread: connect, discover, the measurement of [type] is
 * there, read the battery; then disconnect and report once to [onResult] with every sensor type
 * the device has ([ProbeResult.Ok.types]). A [ConnectionMachine] of its own drives the
 * connection, so a 133 or a drop is closed and retried the same way, until [timeoutMs].
 *
 * Notifications are not turned on: the check does not depend on a CCCD write, and a device
 * that refuses one still passes (the sensor's own setup retries it on every connection).
 * Not bonded: the standard sensor services need no encryption.
 */
class SensorProbe(
    private val link: GattLink,
    private val scheduler: LinkScheduler,
    private val nowMs: () -> Long,
    private val onResult: (ProbeResult) -> Unit,
    private val type: SensorType = SensorType.HEART_RATE,
    private val timeoutMs: Long = PROBE_TIMEOUT_MS
) : GattLink.Listener {

    private var machine: ConnectionMachine? = null

    /** The types the current connection's services have, once [type] is among them; null before. */
    private var found: Set<SensorType>? = null
    private var done = false
    private val deadline = Any()

    fun start(address: String) {
        machine = ConnectionMachine(address, bluetoothOn = true, types = SensorType.entries.toSet())
        link.start(this)
        scheduler.postDelayed(deadline, timeoutMs) { finish(ProbeResult.Failed(ProbeFailure.UNREACHABLE)) }
        feed(LinkEvent.Acquired)
    }

    /** Disconnects; no result. */
    fun cancel() {
        finish(null)
    }

    override fun onEvent(event: LinkEvent) {
        if (done) return
        when (event) {
            // The machine would go on to notifications; the probe reads the battery instead
            is LinkEvent.ServicesOk ->
                if (type in event.found) {
                    found = event.found
                    link.execute(LinkCommand.ReadBattery)
                } else {
                    finish(ProbeResult.Failed(ProbeFailure.MISSING_SERVICE))
                }
            LinkEvent.BtOff -> finish(ProbeResult.Failed(ProbeFailure.BLUETOOTH_OFF))
            else -> {
                if (event is LinkEvent.Disconnected || event == LinkEvent.Connected) found = null
                feed(event)
            }
        }
    }

    /** The answer to [LinkCommand.ReadBattery]; the name is read while still connected. */
    override fun onBattery(percent: Int?) {
        val types = found
        if (!done && types != null) finish(ProbeResult.Ok(link.deviceName, percent, types))
    }

    override fun onMeasurement(type: SensorType, value: ByteArray, elapsedNanos: Long) = Unit

    override fun onGattError(status: Int?) = Unit

    private fun feed(event: LinkEvent) {
        machine?.on(event, nowMs())?.forEach(link::execute)
    }

    private fun finish(result: ProbeResult?) {
        if (done) return
        done = true
        scheduler.cancel(deadline)
        feed(LinkEvent.Released)
        link.stop()
        result?.let(onResult)
    }

    companion object {
        /** Long enough for a direct connect, a 133 and one retry, and the setup. */
        const val PROBE_TIMEOUT_MS = 30_000L

        /**
         * Probes [address] for [type] over [link], suspending until the result; cancelling disconnects.
         * [holdOff] keeps the paired sensors off the device meanwhile (see
         * [SensorHub.holdOff]): its release comes after the probe has closed.
         */
        suspend fun run(
            address: String,
            type: SensorType,
            link: GattLink,
            scheduler: LinkScheduler,
            nowMs: () -> Long,
            holdOff: (String) -> SensorLease
        ): ProbeResult {
            // Posted before the probe starts: the sensor closes its GATT first
            val hold = holdOff(address)
            try {
                return suspendCancellableCoroutine { cont ->
                    val probe = SensorProbe(link, scheduler, nowMs, onResult = { cont.resume(it) }, type = type)
                    scheduler.post { probe.start(address) }
                    cont.invokeOnCancellation { scheduler.post { probe.cancel() } }
                }
            } finally {
                hold.release()
            }
        }
    }
}

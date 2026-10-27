package com.runner.academy.sensor

import com.runner.academy.sensor.SensorDiagEvent.Kind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.util.concurrent.atomic.AtomicBoolean

/** One measurement packet of [type], notified at [elapsedNanos] (`SystemClock.elapsedRealtimeNanos`). */
class Measurement(val type: SensorType, val value: ByteArray, val elapsedNanos: Long)

/** A link event of the device paired for [types], for the diagnostics log. */
data class DeviceDiagEvent(val types: Set<SensorType>, val event: SensorDiagEvent)

/**
 * The paired sensors over Bluetooth LE, one connection per device: a device paired for several
 * types ([PairedSensorStore] holds one entry per type, the same address in each) is connected
 * once, with the notifications of all its types on. One instance per process.
 *
 * - Leases are taken per type ([acquire]) and counted per device: the first lease of any of its
 *   types connects it, the last release closes it.
 * - The devices follow [store]: a new address gets its own connection, a gone one is closed,
 *   a change of a device's types reconnects it ([LinkEvent.TypesChanged]).
 * - Battery and last seen go to the status of every type of the device and back into every
 *   entry of its address (last seen at most once a minute, and when the connection ends).
 * - [SensorLink.NO_PERMISSION] while `BLUETOOTH_CONNECT` (31+) is missing; checked again on
 *   every [acquire].
 * - [holdOff] keeps it off a device while the pairing probe talks to it.
 * - The Bluetooth switch shows in the status of every type, paired or not ([adapter]).
 *
 * Everything runs on the BLE thread ([scheduler]); [acquire], [holdOff], the releases and the
 * flows may be used anywhere.
 *
 * @param newLink a fresh GATT link for a device.
 * @param adapter the switch for the types no device is paired for (a device's link has its own).
 * @param nowMs the machines' clock (`SystemClock.elapsedRealtime`).
 * @param wallMs wall-clock time for last seen.
 */
class SensorHub(
    private val store: PairedSensorStore,
    private val newLink: () -> GattLink,
    private val scheduler: LinkScheduler,
    adapter: AdapterStateWatch,
    private val canConnect: () -> Boolean,
    private val bluetoothOn: () -> Boolean,
    private val nowMs: () -> Long,
    private val wallMs: () -> Long,
    scope: CoroutineScope
) {

    /** Checked on the BLE thread at start and on every [acquire]. */
    private var permitted = true
    private val leases = SensorType.entries.associateWith { 0 }.toMutableMap()
    private val devices = LinkedHashMap<String, Device>()

    /** Until the BLE thread syncs: what the store last knew of each paired device. */
    private val _status = SensorType.entries.associateWith { type ->
        val paired = store.changes.value[type]
        MutableStateFlow(SensorStatus(idleLink(), paired?.batteryPercent, paired?.lastSeenAt))
    }

    private val _measurements = MutableSharedFlow<Measurement>(extraBufferCapacity = BUFFER)

    /** Every measurement of every connected device, tagged with its type. */
    val measurements: SharedFlow<Measurement> = _measurements.asSharedFlow()

    private val _diagnostics = MutableSharedFlow<DeviceDiagEvent>(extraBufferCapacity = BUFFER)

    /** The link events of every paired device, tagged with its types. */
    val diagnostics: SharedFlow<DeviceDiagEvent> = _diagnostics.asSharedFlow()

    fun status(type: SensorType): StateFlow<SensorStatus> = _status.getValue(type).asStateFlow()

    init {
        scheduler.post {
            permitted = canConnect()
            adapter.start { publishAll() }
            sync(store.changes.value)
        }
        store.changes
            .onEach { paired -> scheduler.post { sync(paired) } }
            .launchIn(scope)
    }

    /** Keep the device of [type] connected for [owner] (a name for logs, e.g. `"workout"`). */
    fun acquire(type: SensorType, @Suppress("UNUSED_PARAMETER") owner: String): SensorLease {
        val released = AtomicBoolean(false)
        scheduler.post {
            leases[type] = leases.getValue(type) + 1
            permitted = canConnect()
            devices.values.forEach { it.syncLease() }
            publishAll()
        }
        return SensorLease {
            if (released.compareAndSet(false, true)) {
                scheduler.post {
                    leases[type] = leases.getValue(type) - 1
                    devices.values.forEach { it.syncLease() }
                }
            }
        }
    }

    /**
     * Keeps every connection off [address] until released: a peripheral often takes one
     * connection only, and two GATT clients to one device from one phone trip the stack. An
     * address no paired device has: nothing happens. Leases taken meanwhile connect after it.
     */
    fun holdOff(address: String): SensorLease {
        val released = AtomicBoolean(false)
        var held: Device? = null
        scheduler.post {
            val device = devices[address]
            if (device != null && !released.get()) {
                held = device
                device.holds++
                device.syncLease()
            }
        }
        return SensorLease {
            if (released.compareAndSet(false, true)) {
                scheduler.post {
                    held?.let {
                        it.holds--
                        it.syncLease()
                    }
                }
            }
        }
    }

    /** Reads the signal of the connection of [type]'s device once, for the diagnostics log. */
    fun readRssi(type: SensorType) {
        scheduler.post { deviceOf(type)?.readRssi() }
    }

    private fun deviceOf(type: SensorType): Device? = devices.values.firstOrNull { type in it.types }

    private fun idleLink(): SensorLink = if (bluetoothOn()) SensorLink.IDLE else SensorLink.BLUETOOTH_OFF

    /** Devices to the store: one per address, with the types paired to it. */
    private fun sync(paired: Map<SensorType, PairedSensor>) {
        val byAddress = paired.values.groupBy { it.address }
        for (address in devices.keys.toList()) {
            if (address !in byAddress) devices.remove(address)?.dispose()
        }
        for ((address, sensors) in byAddress) {
            val types = sensors.map { it.type }.toSet()
            val device = devices[address]
            if (device == null) {
                devices[address] = Device(address, types, sensors.first())
            } else {
                device.retype(types)
            }
        }
        publishAll()
    }

    private fun publishAll() {
        for (type in SensorType.entries) {
            _status.getValue(type).value = deviceOf(type)?.status(type) ?: SensorStatus(
                if (permitted) idleLink() else SensorLink.NO_PERMISSION
            )
        }
    }

    /** One paired device: its connection, machine and what it last told. */
    private inner class Device(val address: String, initialTypes: Set<SensorType>, paired: PairedSensor) :
        GattLink.Listener {

        val link: GattLink = newLink()
        private val machine = ConnectionMachine(address, bluetoothOn(), initialTypes)
        val types: Set<SensorType> get() = machine.types

        /** [holdOff]s of this device. */
        var holds = 0

        /** Whether the machine was told [LinkEvent.Acquired]: leased, allowed and not held off. */
        private var machineAcquired = false
        private var batteryPercent: Int? = paired.batteryPercent
        private var lastSeenAt: Long? = paired.lastSeenAt

        /** The last-seen time written to [store]. */
        private var savedSeenAt: Long? = lastSeenAt

        init {
            link.start(this)
            // A switch between the machine's snapshot and the receiver registration is not broadcast
            val on = bluetoothOn()
            if (on != (machine.link != SensorLink.BLUETOOTH_OFF)) feed(if (on) LinkEvent.BtOn else LinkEvent.BtOff)
            syncLease()
        }

        /** Reconnects for [newTypes], or closes first when none of them is leased. */
        fun retype(newTypes: Set<SensorType>) {
            if (newTypes == types) return
            if (!wants(newTypes)) setAcquired(false)
            feed(LinkEvent.TypesChanged(newTypes))
            syncLease()
        }

        fun dispose() {
            setAcquired(false)
            saveSeen()
            link.stop()
        }

        fun syncLease() {
            if (!setAcquired(wants(types))) publishAll()
        }

        private fun wants(of: Set<SensorType>): Boolean = of.sumOf { leases.getValue(it) } > 0 && permitted && holds == 0

        /** Tells the machine when [wanted] changes; false: it had it already. */
        private fun setAcquired(wanted: Boolean): Boolean {
            if (wanted == machineAcquired) return false
            machineAcquired = wanted
            feed(if (wanted) LinkEvent.Acquired else LinkEvent.Released)
            return true
        }

        fun readRssi() {
            if (machine.link == SensorLink.CONNECTED) link.readRssi()
        }

        /**
         * Of a connected device: a type it does not have is idle, one whose notifications did not
         * turn on ([ConnectionMachine.notifying]) is still connecting.
         */
        fun status(type: SensorType): SensorStatus = SensorStatus(
            link = when {
                !permitted -> SensorLink.NO_PERMISSION
                machine.link == SensorLink.CONNECTED && type in machine.absent -> SensorLink.IDLE
                machine.link == SensorLink.CONNECTED && type !in machine.notifying -> SensorLink.CONNECTING
                else -> machine.link
            },
            batteryPercent = batteryPercent,
            lastSeenAt = lastSeenAt
        )

        /** Still this address's device: a disposed one's late callbacks are dropped. */
        private val live: Boolean get() = devices[address] === this

        override fun onEvent(event: LinkEvent) {
            if (live) feed(event)
        }

        override fun onMeasurement(type: SensorType, value: ByteArray, elapsedNanos: Long) {
            if (!live) return
            seen(save = false)
            if (type in types) _measurements.tryEmit(Measurement(type, value, elapsedNanos))
            publishAll()
        }

        override fun onBattery(percent: Int?) {
            if (percent == null || !live) return
            batteryPercent = percent
            diag(Kind.BATTERY, percent)
            seen(save = true)
            publishAll()
        }

        override fun onGattError(status: Int?) {
            if (live) diag(Kind.GATT_ERROR, status)
        }

        override fun onRssi(dbm: Int) {
            if (live) diag(Kind.RSSI, dbm)
        }

        private fun feed(event: LinkEvent) {
            val before = machine.link
            val commands = machine.on(event, nowMs())
            logEvent(event, before, commands)
            if (event is LinkEvent.Disconnected || event == LinkEvent.Released) saveSeen()
            for (command in commands) {
                when (command) {
                    is LinkCommand.ConnectDirect -> diag(Kind.CONNECTING)
                    is LinkCommand.ConnectAuto -> diag(Kind.AUTO_CONNECT)
                    else -> Unit
                }
                link.execute(command)
            }
            publishAll()
        }

        private fun logEvent(event: LinkEvent, before: SensorLink, commands: List<LinkCommand>) {
            when (event) {
                LinkEvent.Connected -> if (machine.link == SensorLink.CONNECTED) diag(Kind.CONNECTED)
                is LinkEvent.Disconnected -> if (LinkCommand.Close in commands) diag(Kind.DISCONNECTED, event.status)
                LinkEvent.BtOff -> if (before != SensorLink.BLUETOOTH_OFF) diag(Kind.BT_OFF)
                LinkEvent.BtOn -> if (before == SensorLink.BLUETOOTH_OFF) diag(Kind.BT_ON)
                is LinkEvent.Timeout ->
                    if (event.id == LinkTimer.SILENCE && LinkCommand.Close in commands) diag(Kind.SILENCE)
                else -> Unit
            }
        }

        /** Data came from the device now; [save] writes it to the store at once. */
        private fun seen(save: Boolean) {
            val now = wallMs()
            lastSeenAt = now
            val saved = savedSeenAt
            if (save || saved == null || now - saved >= SAVE_SEEN_EVERY_MS) saveSeen(force = true)
        }

        /** Into every entry of this address: each type shows the same device. */
        private fun saveSeen(force: Boolean = false) {
            if (!force && lastSeenAt == savedSeenAt) return
            val seenAt = lastSeenAt
            val battery = batteryPercent
            for (type in types) {
                store.update(type, address) {
                    it.copy(lastSeenAt = seenAt ?: it.lastSeenAt, batteryPercent = battery ?: it.batteryPercent)
                }
            }
            savedSeenAt = seenAt
        }

        private fun diag(kind: Kind, value: Int? = null) {
            _diagnostics.tryEmit(DeviceDiagEvent(types, SensorDiagEvent(kind, value)))
        }
    }

    companion object {
        /** How often a steady stream of measurements rewrites the last-seen time in the store. */
        const val SAVE_SEEN_EVERY_MS = 60_000L
        private const val BUFFER = 64
    }
}

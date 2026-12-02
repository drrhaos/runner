package com.runner.academy.sensor

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGatt.GATT_SUCCESS
import android.bluetooth.BluetoothGattCharacteristic
import com.runner.academy.sensor.GattCharacteristic.Companion.BATTERY_LEVEL

/**
 * Carries out a [ConnectionMachine]'s commands for one device and reports back what the radio
 * did. Everything runs on the BLE thread; the listener is never called from inside [execute]
 * (results are posted), so the machine is never fed while it is still deciding.
 */
interface GattLink {

    /** Starts watching the Bluetooth switch; from now on [listener] gets events. */
    fun start(listener: Listener)

    fun execute(command: LinkCommand)

    /**
     * Reads the signal strength of the open connection for the diagnostics log; the result
     * comes as [Listener.onRssi]. Nothing happens without a connection or when the read fails.
     */
    fun readRssi()

    /** Closes the connection, drops the timers and stops watching the switch. */
    fun stop()

    /** The name of the device of the open connection, null when unknown. */
    val deviceName: String?

    interface Listener {
        /** Feed it to the machine. */
        fun onEvent(event: LinkEvent)

        /** A measurement packet of [type], notified at [elapsedNanos]. Comes after [LinkEvent.Sample]. */
        fun onMeasurement(type: SensorType, value: ByteArray, elapsedNanos: Long)

        /** A battery level read or notified; null: the device has none or the read failed. */
        fun onBattery(percent: Int?)

        /** A GATT operation failed with [status]; null: it did not start or timed out. */
        fun onGattError(status: Int?)

        /** The signal strength read by [readRssi], dBm. */
        fun onRssi(dbm: Int) {}
    }
}

/** `BluetoothAdapter.ACTION_STATE_CHANGED` states as machine events. */
object BluetoothStates {
    const val STATE_OFF = BluetoothAdapter.STATE_OFF
    const val STATE_TURNING_ON = BluetoothAdapter.STATE_TURNING_ON
    const val STATE_ON = BluetoothAdapter.STATE_ON
    const val STATE_TURNING_OFF = BluetoothAdapter.STATE_TURNING_OFF

    /** Turning off already counts as off: the connection is closed before the stack goes down. */
    fun event(state: Int): LinkEvent? = when (state) {
        STATE_ON -> LinkEvent.BtOn
        STATE_TURNING_OFF, STATE_OFF -> LinkEvent.BtOff
        else -> null
    }
}

/**
 * The [GattLink] over a [GattConnector]:
 * - `Close` is `close()` of the GATT object (a bare `disconnect()` leaks the client slot and
 *   is what makes the stack answer 133 later); a connect closes the previous object first.
 * - `Discover`, `EnableNotify` (the CCCD `0x2902` of a type's measurement) and `ReadBattery` (`0x2A19`,
 *   then its notifications when it has them) go through a [GattOpQueue]: one at a time, 5 s each.
 * - `Schedule`/`Cancel` are delayed tasks on the BLE thread that come back as [LinkEvent.Timeout].
 * - Callbacks of a closed connection are dropped: each connect starts a new generation.
 */
class BleGattLink(
    private val connector: GattConnector,
    private val adapter: AdapterStateWatch,
    private val scheduler: LinkScheduler,
    private val elapsedNanos: () -> Long
) : GattLink {

    private var listener: GattLink.Listener? = null
    private var gatt: GattHandle? = null

    /** Bumped on every connect and close: results of older connections are stale. */
    private var generation = 0

    private val queue = GattOpQueue(scheduler, start = ::startOp, onFailed = ::onOpFailed)

    override val deviceName: String? get() = gatt?.deviceName

    override fun start(listener: GattLink.Listener) {
        this.listener = listener
        adapter.start { state -> BluetoothStates.event(state)?.let { event -> deliver { onEvent(event) } } }
    }

    override fun stop() {
        adapter.stop()
        close()
        LinkTimer.entries.forEach { scheduler.cancel(timerToken(it)) }
        listener = null
    }

    override fun execute(command: LinkCommand) {
        when (command) {
            LinkCommand.Close -> close()
            is LinkCommand.ConnectDirect -> connect(command.address, autoConnect = false)
            is LinkCommand.ConnectAuto -> connect(command.address, autoConnect = true)
            LinkCommand.Discover -> queue.add(GattOp.Discover)
            is LinkCommand.EnableNotify -> queue.add(GattOp.EnableNotify(command.type.measurement))
            LinkCommand.ReadBattery -> readBattery()
            is LinkCommand.Schedule -> {
                val token = timerToken(command.id)
                scheduler.cancel(token)
                scheduler.postDelayed(token, command.ms) { listener?.onEvent(LinkEvent.Timeout(command.id)) }
            }
            is LinkCommand.Cancel -> scheduler.cancel(timerToken(command.id))
        }
    }

    override fun readRssi() {
        if (gatt != null) queue.add(GattOp.ReadRssi)
    }

    private fun connect(address: String, autoConnect: Boolean) {
        close()
        val gen = generation
        gatt = connector.connect(address, autoConnect, Callback(gen))
        if (gatt == null) deliver(gen) { onEvent(LinkEvent.Disconnected(GATT_FAILURE)) }
    }

    private fun close() {
        queue.clear()
        gatt?.close()
        gatt = null
        generation++
    }

    private fun readBattery() {
        val properties = gatt?.properties(BATTERY_LEVEL)
        if (properties != null && properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
            queue.add(GattOp.Read(BATTERY_LEVEL))
        } else {
            deliver { onBattery(null) }
        }
    }

    private fun startOp(op: GattOp): Boolean {
        val g = gatt ?: return false
        return when (op) {
            GattOp.Discover -> g.discoverServices()
            is GattOp.EnableNotify -> g.enableNotifications(op.characteristic)
            is GattOp.Read -> g.read(op.characteristic)
            GattOp.ReadRssi -> g.readRssi()
        }
    }

    private fun onOpFailed(op: GattOp, status: Int?) {
        // Only for the log: a failure says nothing about the heart rate
        if (op == GattOp.ReadRssi) return
        val battery = when (op) {
            GattOp.Discover, GattOp.ReadRssi -> false
            is GattOp.EnableNotify -> op.characteristic == BATTERY_LEVEL
            is GattOp.Read -> true
        }
        deliver {
            onGattError(status)
            when {
                // A battery failure is harmless: the heart rate works without it
                !battery -> onEvent(failedEvent(op))
                op is GattOp.Read -> onBattery(null)
            }
        }
    }

    /** Posts [call] to the listener; dropped if the connection of [gen] is gone by then. */
    private fun deliver(gen: Int = generation, call: GattLink.Listener.() -> Unit) {
        scheduler.post { if (gen == generation) listener?.call() }
    }

    /** One object per timer of this link: `Handler.removeCallbacksAndMessages` matches by identity. */
    private val timerTokens = LinkTimer.entries.associateWith { Any() }

    private fun timerToken(id: LinkTimer): Any = timerTokens.getValue(id)

    private inner class Callback(private val gen: Int) : GattCallback {

        private val current: Boolean get() = gen == generation

        override fun onConnectionStateChange(status: Int, connected: Boolean) {
            if (!current) return
            if (connected && status == GATT_SUCCESS) {
                deliver(gen) { onEvent(LinkEvent.Connected) }
            } else {
                queue.clear()
                deliver(gen) { onEvent(LinkEvent.Disconnected(status)) }
            }
        }

        override fun onServicesDiscovered(status: Int) {
            if (!current || !queue.finish(GattOp.Discover, status)) return
            val found = SensorType.entries.filter { gatt?.properties(it.measurement) != null }.toSet()
            deliver(gen) { onEvent(LinkEvent.ServicesOk(found)) }
        }

        override fun onDescriptorWrite(characteristic: GattCharacteristic, status: Int) {
            if (!current || !queue.finish(GattOp.EnableNotify(characteristic), status)) return
            typeOf(characteristic)?.let { type -> deliver(gen) { onEvent(LinkEvent.NotifyEnabled(type)) } }
        }

        override fun onCharacteristicRead(characteristic: GattCharacteristic, value: ByteArray, status: Int) {
            if (!current || characteristic != BATTERY_LEVEL) return
            if (!queue.finish(GattOp.Read(BATTERY_LEVEL), status)) return
            val percent = batteryPercent(value)
            deliver(gen) { onBattery(percent) }
            val properties = gatt?.properties(BATTERY_LEVEL) ?: 0
            if (percent != null && properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                queue.add(GattOp.EnableNotify(BATTERY_LEVEL))
            }
        }

        override fun onCharacteristicChanged(characteristic: GattCharacteristic, value: ByteArray) {
            if (!current) return
            if (characteristic == BATTERY_LEVEL) {
                batteryPercent(value)?.let { deliver(gen) { onBattery(it) } }
                return
            }
            val type = typeOf(characteristic) ?: return
            val at = elapsedNanos()
            deliver(gen) {
                onEvent(LinkEvent.Sample)
                onMeasurement(type, value, at)
            }
        }

        override fun onReadRemoteRssi(rssi: Int, status: Int) {
            if (!current || !queue.finish(GattOp.ReadRssi, status)) return
            deliver(gen) { onRssi(rssi) }
        }
    }

    companion object {
        /** The status of a connect that did not even start (`BluetoothGatt.GATT_FAILURE`). */
        const val GATT_FAILURE = BluetoothGatt.GATT_FAILURE

        /** A measurement's notifications failing is that type's; anything else fails the setup. */
        private fun failedEvent(op: GattOp): LinkEvent =
            (op as? GattOp.EnableNotify)?.let { typeOf(it.characteristic) }?.let { LinkEvent.NotifyFailed(it) }
                ?: LinkEvent.OpFailed

        /** The sensor type whose measurement [characteristic] is; null for another one. */
        private fun typeOf(characteristic: GattCharacteristic): SensorType? =
            SensorType.entries.firstOrNull { it.measurement == characteristic }

        /** Battery Level is one byte, 0–100 %. */
        private fun batteryPercent(value: ByteArray): Int? =
            value.firstOrNull()?.toInt()?.and(0xFF)?.takeIf { it <= 100 }
    }
}

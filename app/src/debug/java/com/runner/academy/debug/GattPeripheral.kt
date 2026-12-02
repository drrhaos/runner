package com.runner.academy.debug

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import com.runner.academy.sensor.GattCharacteristic
import com.runner.academy.sensor.GattUuids
import java.util.UUID

/**
 * The debug build's peripheral simulator, for checking the sensors against a second phone: a
 * GATT server with the services of a [PeripheralScenario] (Heart Rate, Running Speed and
 * Cadence) and Battery, advertising them and notifying [PeripheralScript]'s packets once a
 * second to the clients that subscribed.
 *
 * - All state lives on the main thread: every server callback is posted to it and answered there.
 * - Notifications go one at a time, the next after `onNotificationSent`.
 * - Advertising runs from start to stop: the phone advertises from a random address that may
 *   change when advertising restarts, so a [PeripheralScenario.DROPOUTS] break drops and refuses
 *   connections instead (the other phone can reconnect to the same address after it).
 * - The SC Control Point is there because the profile asks for it with Total Distance; it
 *   answers every request "not supported".
 *
 * The caller holds `BLUETOOTH_ADVERTISE` and `BLUETOOTH_CONNECT` (31+).
 */
@SuppressLint("MissingPermission")
class GattPeripheral(private val context: Context, private val onStatus: (Status) -> Unit) {

    /** @param error why it stopped or could not advertise: an `AdvertiseCallback` code, or [SERVICE_FAILED]. */
    data class Status(val running: Boolean, val advertising: Boolean, val clients: Int, val error: Int? = null)

    private class Notification(val device: BluetoothDevice, val characteristic: BluetoothGattCharacteristic, val value: ByteArray, val indicate: Boolean)

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var server: BluetoothGattServer? = null
    private var scenario = PeripheralScenario.STEADY
    private var script = PeripheralScript(scenario)
    private var startedAt = 0L
    private val pendingServices = ArrayDeque<BluetoothGattService>()
    private val clients = linkedSetOf<BluetoothDevice>()

    /** CCCD on, by characteristic. */
    private val subscribed = mutableMapOf<UUID, MutableSet<BluetoothDevice>>()
    private val outbox = ArrayDeque<Notification>()
    private var sending = false
    private var advertising = false
    private var error: Int? = null

    /** False through a [PeripheralScenario.DROPOUTS] break. */
    private var online = true

    val running: Boolean get() = server != null

    /** Opens the server with [scenario]'s services; advertising and ticks start once they are added. */
    fun start(scenario: PeripheralScenario): Boolean {
        stop()
        val opened = manager?.openGattServer(context, callback) ?: return false
        server = opened
        this.scenario = scenario
        script = PeripheralScript(scenario)
        online = true
        error = null
        pendingServices += services()
        opened.addService(pendingServices.removeFirst())
        publish()
        return true
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        stopAdvertising()
        server?.let { s ->
            clients.forEach { s.cancelConnection(it) }
            s.close()
        }
        server = null
        pendingServices.clear()
        clients.clear()
        subscribed.clear()
        outbox.clear()
        sending = false
        publish()
    }

    private fun services(): List<BluetoothGattService> = buildList {
        for (type in scenario.types) {
            val characteristics = mutableListOf(notifying(type.measurement.uuid))
            if (type.measurement == GattCharacteristic.RSC_MEASUREMENT) {
                characteristics += readable(GattCharacteristic.RSC_FEATURE.uuid)
                characteristics += controlPoint()
            }
            add(service(type.measurement.service, characteristics))
        }
        add(service(GattUuids.BATTERY_SERVICE, listOf(readable(GattCharacteristic.BATTERY_LEVEL.uuid))))
    }

    private fun service(uuid: UUID, characteristics: List<BluetoothGattCharacteristic>) =
        BluetoothGattService(uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply { characteristics.forEach(::addCharacteristic) }

    private fun notifying(uuid: UUID) =
        BluetoothGattCharacteristic(uuid, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0).withCccd()

    private fun controlPoint() = BluetoothGattCharacteristic(
        GattCharacteristic.SC_CONTROL_POINT.uuid,
        BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_INDICATE,
        BluetoothGattCharacteristic.PERMISSION_WRITE
    ).withCccd()

    private fun BluetoothGattCharacteristic.withCccd() = apply {
        addDescriptor(BluetoothGattDescriptor(GattUuids.CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
    }

    private fun readable(uuid: UUID) =
        BluetoothGattCharacteristic(uuid, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ)

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post { onAdded(status) }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post { onConnection(device, newState == BluetoothProfile.STATE_CONNECTED) }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            val value = when (characteristic.uuid) {
                GattCharacteristic.BATTERY_LEVEL.uuid -> byteArrayOf(SimulatedRunScenario.BATTERY_PERCENT.toByte())
                GattCharacteristic.RSC_FEATURE.uuid -> RSC_FEATURES
                else -> null
            }
            handler.post { respond(device, requestId, offset, value) }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            handler.post { onControlPoint(device, requestId, characteristic, preparedWrite, responseNeeded, value) }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            val uuid = descriptor.characteristic.uuid
            handler.post {
                val on = subscribed[uuid]?.contains(device) == true
                respond(device, requestId, offset, if (on) CCCD_ON else CCCD_OFF)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            val uuid = descriptor.characteristic.uuid
            handler.post { onCccd(device, requestId, uuid, preparedWrite, responseNeeded, value) }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post {
                sending = false
                sendNext()
            }
        }
    }

    private fun onAdded(status: Int) {
        val s = server ?: return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            stop()
            error = SERVICE_FAILED
            publish()
            return
        }
        val next = pendingServices.removeFirstOrNull()
        if (next != null) {
            s.addService(next)
            return
        }
        startedAt = SystemClock.elapsedRealtime()
        startAdvertising()
        tick()
    }

    private fun onConnection(device: BluetoothDevice, connected: Boolean) {
        val s = server ?: return
        when {
            connected && !online -> s.cancelConnection(device)
            connected -> clients += device
            else -> {
                clients -= device
                subscribed.values.forEach { it -= device }
                outbox.removeAll { it.device == device }
            }
        }
        publish()
    }

    private fun onCccd(device: BluetoothDevice, requestId: Int, uuid: UUID, prepared: Boolean, responseNeeded: Boolean, value: ByteArray?) {
        val s = server ?: return
        if (prepared) {
            if (responseNeeded) s.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            return
        }
        // Bit 0 notifications, bit 1 indications
        val on = value != null && value.isNotEmpty() && value[0].toInt() and 0x03 != 0
        val devices = subscribed.getOrPut(uuid) { mutableSetOf() }
        if (on) devices += device else devices -= device
        if (responseNeeded) s.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
    }

    /** Every SC Control Point request is answered "op code not supported" (by indication). */
    private fun onControlPoint(
        device: BluetoothDevice,
        requestId: Int,
        characteristic: BluetoothGattCharacteristic,
        prepared: Boolean,
        responseNeeded: Boolean,
        value: ByteArray?
    ) {
        val s = server ?: return
        if (prepared || characteristic.uuid != GattCharacteristic.SC_CONTROL_POINT.uuid || value == null || value.isEmpty()) {
            if (responseNeeded) s.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            return
        }
        if (responseNeeded) s.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        if (subscribed[characteristic.uuid]?.contains(device) == true) {
            outbox += Notification(device, characteristic, byteArrayOf(CONTROL_POINT_RESPONSE, value[0], OP_CODE_NOT_SUPPORTED), indicate = true)
            sendNext()
        }
    }

    private fun respond(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray?) {
        val s = server ?: return
        if (value == null || offset > value.size) {
            s.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
        } else {
            s.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
        }
    }

    private fun tick() {
        val tick = script.at(SystemClock.elapsedRealtime() - startedAt)
        if (tick.online != online) {
            online = tick.online
            if (!online) server?.let { s -> clients.toList().forEach { s.cancelConnection(it) } }
            publish()
        }
        tick.heartRate?.let { queue(GattCharacteristic.HEART_RATE_MEASUREMENT, it) }
        tick.rsc?.let { queue(GattCharacteristic.RSC_MEASUREMENT, it) }
        sendNext()
        handler.postDelayed(::tick, TICK_MS)
    }

    private fun queue(target: GattCharacteristic, value: ByteArray) {
        val characteristic = server?.getService(target.service)?.getCharacteristic(target.uuid) ?: return
        // A client that cannot keep up gets the newest packets, not a growing backlog
        if (outbox.size > MAX_OUTBOX) outbox.removeFirst()
        subscribed[target.uuid].orEmpty().forEach { outbox += Notification(it, characteristic, value, indicate = false) }
    }

    @Suppress("DEPRECATION")
    private fun sendNext() {
        val s = server ?: return
        while (!sending) {
            val n = outbox.removeFirstOrNull() ?: return
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                s.notifyCharacteristicChanged(n.device, n.characteristic, n.indicate, n.value) == BluetoothStatusCodes.SUCCESS
            } else {
                n.characteristic.value = n.value
                s.notifyCharacteristicChanged(n.device, n.characteristic, n.indicate)
            }
            // Not started: dropped, like a packet the radio lost
            sending = started
        }
    }

    private fun startAdvertising() {
        val advertiser = manager?.adapter?.bluetoothLeAdvertiser ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder().apply {
            scenario.types.forEach { addServiceUuid(ParcelUuid(it.measurement.service)) }
        }.build()
        // A long phone name does not fit the 31-byte scan response: then none
        val nameFits = (manager.adapter?.name?.toByteArray()?.size ?: Int.MAX_VALUE) <= MAX_NAME_BYTES
        val response = AdvertiseData.Builder().setIncludeDeviceName(nameFits).build()
        advertiser.startAdvertising(settings, data, response, advertiseCallback)
    }

    private fun stopAdvertising() {
        manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        advertising = false
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            handler.post {
                if (server == null) return@post
                advertising = true
                error = null
                publish()
            }
        }

        override fun onStartFailure(errorCode: Int) {
            handler.post {
                advertising = false
                error = errorCode
                publish()
            }
        }
    }

    private fun publish() {
        onStatus(Status(running, advertising && online, clients.size, error))
    }

    companion object {
        /** [Status.error] when the stack refused a service. */
        const val SERVICE_FAILED = -1

        /** Stride, total distance and walking/running status supported. */
        private val RSC_FEATURES = byteArrayOf(0x07, 0x00)
        private val CCCD_ON = byteArrayOf(0x01, 0x00)
        private val CCCD_OFF = byteArrayOf(0x00, 0x00)
        private const val CONTROL_POINT_RESPONSE: Byte = 0x10
        private const val OP_CODE_NOT_SUPPORTED: Byte = 0x02
        private const val TICK_MS = 1_000L
        private const val MAX_OUTBOX = 16

        /** The 31-byte scan response less the name field's length and type bytes. */
        private const val MAX_NAME_BYTES = 29
    }
}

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
import com.runner.academy.sensor.SensorType
import java.util.UUID

/**
 * The debug build's peripheral simulator, for checking the sensors against a second phone: a
 * GATT server with the services of a [PeripheralScenario] (Heart Rate, Running Speed and
 * Cadence) and Battery, advertising them and notifying [PeripheralScript]'s packets to the
 * clients that subscribed, once a second.
 *
 * Everything runs on the main thread; the server's callbacks are posted to it. The caller
 * holds `BLUETOOTH_ADVERTISE` and `BLUETOOTH_CONNECT` (31+).
 */
@SuppressLint("MissingPermission")
class GattPeripheral(private val context: Context, private val onStatus: (Status) -> Unit) {

    /** @param error the `AdvertiseCallback` error code when advertising could not start. */
    data class Status(val running: Boolean, val advertising: Boolean, val clients: Int, val error: Int? = null)

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var server: BluetoothGattServer? = null
    private var scenario = PeripheralScenario.STEADY
    private var script = PeripheralScript(scenario)
    private var startedAt = 0L
    private val pending = ArrayDeque<BluetoothGattService>()
    private val clients = linkedSetOf<BluetoothDevice>()
    private val subscribed = mutableMapOf<UUID, MutableSet<BluetoothDevice>>()
    private var advertising = false

    /** False through a [PeripheralScenario.DROPOUTS] break. */
    private var online = true
    private var advertiseError: Int? = null

    val running: Boolean get() = server != null

    /** Opens the server with [scenario]'s services; advertising and ticks start once they are added. */
    fun start(scenario: PeripheralScenario): Boolean {
        stop()
        val opened = manager?.openGattServer(context, callback) ?: return false
        server = opened
        this.scenario = scenario
        script = PeripheralScript(scenario)
        online = true
        pending += services(scenario.types)
        opened.addService(pending.removeFirst())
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
        pending.clear()
        clients.clear()
        subscribed.clear()
        advertiseError = null
        publish()
    }

    private fun services(types: Set<SensorType>): List<BluetoothGattService> = buildList {
        if (SensorType.HEART_RATE in types) {
            add(service(GattUuids.HEART_RATE_SERVICE, notifying(GattCharacteristic.HEART_RATE_MEASUREMENT.uuid)))
        }
        if (SensorType.FOOT_POD in types) {
            add(service(GattUuids.RUNNING_SPEED_CADENCE_SERVICE, notifying(GattCharacteristic.RSC_MEASUREMENT.uuid), readable(RSC_FEATURE)))
        }
        add(service(GattUuids.BATTERY_SERVICE, notifying(GattCharacteristic.BATTERY_LEVEL.uuid, readable = true)))
    }

    private fun service(uuid: UUID, vararg characteristics: BluetoothGattCharacteristic) =
        BluetoothGattService(uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply { characteristics.forEach(::addCharacteristic) }

    private fun notifying(uuid: UUID, readable: Boolean = false): BluetoothGattCharacteristic {
        val properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY or if (readable) BluetoothGattCharacteristic.PROPERTY_READ else 0
        val permissions = if (readable) BluetoothGattCharacteristic.PERMISSION_READ else 0
        return BluetoothGattCharacteristic(uuid, properties, permissions).apply {
            addDescriptor(
                BluetoothGattDescriptor(
                    GattUuids.CCCD,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
                )
            )
        }
    }

    private fun readable(uuid: UUID) =
        BluetoothGattCharacteristic(uuid, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ)

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post {
                val s = server ?: return@post
                val next = pending.removeFirstOrNull()
                when {
                    next != null -> s.addService(next)
                    else -> {
                        startedAt = SystemClock.elapsedRealtime()
                        startAdvertising()
                        tick()
                    }
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    clients += device
                } else {
                    clients -= device
                    subscribed.values.forEach { it -= device }
                }
                publish()
            }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            val value = when (characteristic.uuid) {
                GattCharacteristic.BATTERY_LEVEL.uuid -> byteArrayOf(BATTERY_PERCENT.toByte())
                // Stride and total distance supported
                RSC_FEATURE -> byteArrayOf(0x03, 0x00)
                else -> null
            }
            respond(device, requestId, offset, value)
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            val on = subscribed[descriptor.characteristic.uuid]?.contains(device) == true
            respond(device, requestId, offset, if (on) NOTIFY_ON else NOTIFY_OFF)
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
            val on = value != null && value.isNotEmpty() && value[0].toInt() and 0x01 != 0
            handler.post {
                val devices = subscribed.getOrPut(uuid) { mutableSetOf() }
                if (on) devices += device else devices -= device
            }
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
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
            if (online) startAdvertising() else goOffline()
        }
        tick.heartRate?.let { notify(GattCharacteristic.HEART_RATE_MEASUREMENT, it) }
        tick.rsc?.let { notify(GattCharacteristic.RSC_MEASUREMENT, it) }
        handler.postDelayed(::tick, TICK_MS)
    }

    private fun goOffline() {
        stopAdvertising()
        server?.let { s -> clients.toList().forEach { s.cancelConnection(it) } }
        publish()
    }

    @Suppress("DEPRECATION")
    private fun notify(target: GattCharacteristic, value: ByteArray) {
        val s = server ?: return
        val characteristic = s.getService(target.service)?.getCharacteristic(target.uuid) ?: return
        for (device in subscribed[target.uuid].orEmpty().toList()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                s.notifyCharacteristicChanged(device, characteristic, false, value)
            } else {
                characteristic.value = value
                s.notifyCharacteristicChanged(device, characteristic, false)
            }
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
            if (SensorType.HEART_RATE in scenario.types) addServiceUuid(ParcelUuid(GattUuids.HEART_RATE_SERVICE))
            if (SensorType.FOOT_POD in scenario.types) addServiceUuid(ParcelUuid(GattUuids.RUNNING_SPEED_CADENCE_SERVICE))
        }.build()
        val response = AdvertiseData.Builder().setIncludeDeviceName(true).build()
        advertiser.startAdvertising(settings, data, response, advertiseCallback)
        advertising = true
        publish()
    }

    private fun stopAdvertising() {
        if (!advertising) return
        manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        advertising = false
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            handler.post {
                advertiseError = null
                publish()
            }
        }

        override fun onStartFailure(errorCode: Int) {
            handler.post {
                advertising = false
                advertiseError = errorCode
                publish()
            }
        }
    }

    private fun publish() {
        onStatus(Status(running, advertising, clients.size, advertiseError))
    }

    private companion object {
        val RSC_FEATURE: UUID = GattUuids.uuid16(0x2A54)
        val NOTIFY_ON = byteArrayOf(0x01, 0x00)
        val NOTIFY_OFF = byteArrayOf(0x00, 0x00)
        const val BATTERY_PERCENT = 87
        const val TICK_MS = 1_000L
    }
}

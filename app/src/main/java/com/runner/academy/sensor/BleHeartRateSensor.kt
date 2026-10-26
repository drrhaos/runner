package com.runner.academy.sensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The paired heart-rate sensor over Bluetooth LE: the heart-rate side of the [hub], which holds
 * the connection (shared with the other types of the same device). One instance per process
 * ([com.runner.academy.AppContainer.heartRateSensor]).
 *
 * Samples are the hub's Heart Rate Measurement packets ([HeartRateParser], [HeartRateMeasurement.toSample]);
 * diagnostics are the events of the device paired for the heart rate.
 */
class BleHeartRateSensor(private val hub: SensorHub, scope: CoroutineScope) : HeartRateSensor {

    override val status: StateFlow<SensorStatus> = hub.status(SensorType.HEART_RATE)

    private val _samples = MutableSharedFlow<HeartRateSample>(extraBufferCapacity = BUFFER)
    override val samples: SharedFlow<HeartRateSample> = _samples.asSharedFlow()

    private val _diagnostics = MutableSharedFlow<SensorDiagEvent>(extraBufferCapacity = BUFFER)
    override val diagnostics: SharedFlow<SensorDiagEvent> = _diagnostics.asSharedFlow()

    init {
        hub.measurements
            .onEach { m ->
                if (m.type == SensorType.HEART_RATE) {
                    HeartRateParser.parse(m.value)?.let { _samples.tryEmit(it.toSample(m.elapsedNanos)) }
                }
            }
            .launchIn(scope)
        hub.diagnostics
            .onEach { if (SensorType.HEART_RATE in it.types) _diagnostics.tryEmit(it.event) }
            .launchIn(scope)
    }

    override fun acquire(owner: String): SensorLease = hub.acquire(SensorType.HEART_RATE, owner)

    override fun readRssi() = hub.readRssi(SensorType.HEART_RATE)

    private companion object {
        const val BUFFER = 64
    }
}

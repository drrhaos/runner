package com.runner.academy.sensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The [type] side of the [hub], which holds the connection (shared with the other types of the
 * same device): its status, its measurements through [decode], and the link events of the
 * device paired for it.
 *
 * @param decode a measurement packet and its arrival time to a sample; null drops the packet.
 */
abstract class HubSensorFeed<T : Any>(
    private val hub: SensorHub,
    private val type: SensorType,
    scope: CoroutineScope,
    decode: (ByteArray, Long) -> T?
) : SensorFeed<T> {

    override val status: StateFlow<SensorStatus> = hub.status(type)

    private val _samples = MutableSharedFlow<T>(extraBufferCapacity = BUFFER)
    override val samples: SharedFlow<T> = _samples.asSharedFlow()

    private val _diagnostics = MutableSharedFlow<SensorDiagEvent>(extraBufferCapacity = BUFFER)
    override val diagnostics: SharedFlow<SensorDiagEvent> = _diagnostics.asSharedFlow()

    init {
        hub.measurements
            .onEach { m -> if (m.type == type) decode(m.value, m.elapsedNanos)?.let { _samples.tryEmit(it) } }
            .launchIn(scope)
        hub.diagnostics
            .onEach { if (type in it.types) _diagnostics.tryEmit(it.event) }
            .launchIn(scope)
    }

    override fun acquire(owner: String): SensorLease = hub.acquire(type, owner)

    override fun readRssi() = hub.readRssi(type)

    private companion object {
        const val BUFFER = 64
    }
}

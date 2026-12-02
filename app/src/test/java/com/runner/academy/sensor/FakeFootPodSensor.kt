package com.runner.academy.sensor

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** A [FootPodSensor] driven by the test: no radio, leases are only counted. */
class FakeFootPodSensor(link: SensorLink = SensorLink.IDLE) : FootPodSensor {

    private val _status = MutableStateFlow(SensorStatus(link))
    override val status: StateFlow<SensorStatus> = _status.asStateFlow()

    private val _samples = MutableSharedFlow<FootPodSample>(extraBufferCapacity = BUFFER)
    override val samples: SharedFlow<FootPodSample> = _samples.asSharedFlow()

    override val diagnostics: SharedFlow<SensorDiagEvent> = MutableSharedFlow<SensorDiagEvent>().asSharedFlow()

    private val held = mutableListOf<String>()

    /** Owners of the leases taken and not yet released. */
    val owners: List<String> get() = synchronized(held) { held.toList() }

    override fun acquire(owner: String): SensorLease {
        synchronized(held) { held += owner }
        var released = false
        return SensorLease {
            synchronized(held) {
                if (!released) held.remove(owner)
                released = true
            }
        }
    }

    /** A reading at [atNanos]: [cadence] as the pod counts it, [speedMps] uncalibrated. */
    fun emit(atNanos: Long, speedMps: Double? = 3.0, cadence: Int? = 170, stepM: Double? = 1.06, running: Boolean = true) {
        _samples.tryEmit(FootPodSample(atNanos, speedMps, cadence, stepM, running))
    }

    fun setLink(link: SensorLink) {
        _status.value = SensorStatus(link)
    }

    private companion object {
        const val BUFFER = 256
    }
}

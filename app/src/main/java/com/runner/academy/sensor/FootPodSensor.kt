package com.runner.academy.sensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** The paired foot pod: speed, cadence and step length as the device measures them. */
interface FootPodSensor : SensorFeed<FootPodSample>

/**
 * The paired foot pod over Bluetooth LE: RSC Measurement packets of the [hub] ([RscParser],
 * [RscMeasurement.toSample]). One instance per process ([com.runner.academy.AppContainer.footPodSensor]).
 */
class BleFootPodSensor(hub: SensorHub, scope: CoroutineScope) :
    HubSensorFeed<FootPodSample>(hub, SensorType.FOOT_POD, scope, { value, at ->
        RscParser.parse(value)?.toSample(at)
    }),
    FootPodSensor

/** The foot pod on a device without Bluetooth LE: always idle, never a sample. */
object UnavailableFootPodSensor : FootPodSensor {
    override val status: StateFlow<SensorStatus> = MutableStateFlow(SensorStatus(SensorLink.IDLE)).asStateFlow()
    override val samples: SharedFlow<FootPodSample> = MutableSharedFlow<FootPodSample>().asSharedFlow()
    override val diagnostics: SharedFlow<SensorDiagEvent> = MutableSharedFlow<SensorDiagEvent>().asSharedFlow()

    override fun acquire(owner: String): SensorLease = SensorLease { }
}

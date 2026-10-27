package com.runner.academy.service

import com.runner.academy.sensor.FootPodSensor
import com.runner.academy.sensor.PairedSensor
import com.runner.academy.sensor.SensorType
import kotlinx.coroutines.flow.StateFlow

/**
 * What the workout service needs of the foot pod: the shared sensor, the pairing (whether there
 * is one, its cadence doubling and calibration) and a way to write what a run learned back into
 * the pairing ([update]: the entry's change, ignored when the pod is gone or replaced).
 */
class FootPodSource(
    val sensor: FootPodSensor,
    val paired: StateFlow<Map<SensorType, PairedSensor>>,
    val update: ((PairedSensor) -> PairedSensor) -> Unit
) {
    val pairing: PairedSensor? get() = paired.value[SensorType.FOOT_POD]

    val isPaired: Boolean get() = pairing != null
}

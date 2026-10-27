package com.runner.academy.sensor

import kotlinx.coroutines.CoroutineScope

/**
 * The paired heart-rate sensor over Bluetooth LE: Heart Rate Measurement packets of the [hub]
 * ([HeartRateParser], [HeartRateMeasurement.toSample]). One instance per process
 * ([com.runner.academy.AppContainer.heartRateSensor]).
 */
class BleHeartRateSensor(hub: SensorHub, scope: CoroutineScope) :
    HubSensorFeed<HeartRateSample>(hub, SensorType.HEART_RATE, scope, { value, at ->
        HeartRateParser.parse(value)?.toSample(at)
    }),
    HeartRateSensor

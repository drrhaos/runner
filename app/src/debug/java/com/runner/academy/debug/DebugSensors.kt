package com.runner.academy.debug

import android.content.Context
import android.content.Intent
import android.view.View
import androidx.core.content.edit
import com.google.android.material.switchmaterial.SwitchMaterial
import com.runner.academy.R
import com.runner.academy.sensor.PairedSensor
import com.runner.academy.sensor.SensorOverride
import com.runner.academy.sensor.SensorType
import kotlinx.coroutines.CoroutineScope

/**
 * Debug-only sensors: the hidden "simulate sensors" switch in Settings and, while it is on, the
 * [SimulatedDevice] (heart rate and foot pod) with a made-up pairing for the whole process; and
 * the way to the [PeripheralActivity] for checking against a second phone. The flag
 * lives in its own preferences (`debug`) and is read once per process: the sensor in the
 * container is lazy and swapping it under a running workout is not worth the risk.
 */
object DebugSensors {

    const val PREFS_NAME = "debug"
    /** Named when it was the heart rate alone; now the whole simulated device. */
    private const val KEY_SIMULATED_HR = "simulated_hr"

    /** A made-up address: nothing ever connects to it. */
    const val SIMULATED_ADDRESS = "00:00:00:00:00:00"

    fun bind(row: View) {
        val switch = row.findViewById<SwitchMaterial>(R.id.switch_debug_simulated_sensor) ?: return
        val prefs = row.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        switch.isChecked = prefs.getBoolean(KEY_SIMULATED_HR, false)
        (row.findViewById<View>(R.id.row_debug_simulated_sensor) ?: row).setOnClickListener { switch.toggle() }
        switch.setOnCheckedChangeListener { _, checked -> prefs.edit { putBoolean(KEY_SIMULATED_HR, checked) } }
        row.findViewById<View>(R.id.row_debug_peripheral)?.setOnClickListener {
            it.context.startActivity(Intent(it.context, PeripheralActivity::class.java))
        }
    }

    fun sensorOverride(context: Context, scope: CoroutineScope): SensorOverride? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_SIMULATED_HR, false)) return null
        val name = context.getString(R.string.debug_simulated_sensor_name)
        val device = SimulatedDevice(scope)
        return SensorOverride(
            heartRate = device.heartRate,
            footPod = device.footPod,
            pairing = SensorType.entries.associateWith { type ->
                PairedSensor(type, SIMULATED_ADDRESS, name, pairedAt = 0L, lastSeenAt = null, batteryPercent = null)
            }
        )
    }
}

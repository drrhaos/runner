package com.runner.academy.debug

import android.content.Context
import android.content.pm.PackageManager
import android.view.LayoutInflater
import androidx.core.content.edit
import com.google.android.material.switchmaterial.SwitchMaterial
import com.runner.academy.AppContainer
import com.runner.academy.R
import com.runner.academy.sensor.BleFootPodSensor
import com.runner.academy.sensor.BleHeartRateSensor
import com.runner.academy.sensor.PairedSensor
import com.runner.academy.sensor.PairedSensorStore
import com.runner.academy.sensor.SensorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DebugSensorsTest {

    private val app = RuntimeEnvironment.getApplication()
    private val debugPrefs get() = app.getSharedPreferences(DebugSensors.PREFS_NAME, Context.MODE_PRIVATE)
    private val real = PairedSensor(SensorType.HEART_RATE, "AA:BB:CC:DD:EE:FF", "HR Strap 10", 1L, null, null)

    @Before
    fun setUp() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE, true)
        debugPrefs.edit { clear() }
        app.getSharedPreferences(PairedSensorStore.PREFS_NAME, Context.MODE_PRIVATE).edit { clear() }
    }

    @Test
    fun `switch off - the real sensor and the real pairing`() {
        val container = AppContainer(app)
        container.pairedSensorStore.put(real)

        assertTrue(container.heartRateSensor is BleHeartRateSensor)
        assertTrue(container.footPodSensor is BleFootPodSensor)
        assertSame(container.pairedSensorStore.changes, container.pairedSensors)
    }

    @Test
    fun `switch on - one simulated device for both types and its own pairing, the store untouched`() {
        AppContainer(app).pairedSensorStore.put(real)
        debugPrefs.edit { putBoolean("simulated_hr", true) }

        val container = AppContainer(app)

        assertTrue(container.heartRateSensor !is BleHeartRateSensor)
        assertTrue(container.footPodSensor !is BleFootPodSensor)
        for (type in listOf(SensorType.HEART_RATE, SensorType.FOOT_POD)) {
            val paired = container.pairedSensors.value.getValue(type)
            assertEquals(DebugSensors.SIMULATED_ADDRESS, paired.address)
            assertEquals(app.getString(R.string.debug_simulated_sensor_name), paired.name)
        }
        assertEquals(real, container.pairedSensorStore.get(SensorType.HEART_RATE))
    }

    @Test
    fun `switch on - forget and pair never touch the real store`() {
        AppContainer(app).pairedSensorStore.put(real)
        debugPrefs.edit { putBoolean("simulated_hr", true) }
        val container = AppContainer(app)

        container.pairSensor(real.copy(address = "11:22:33:44:55:66", name = "HR Strap 9"))
        assertEquals(DebugSensors.SIMULATED_ADDRESS, container.pairedSensors.value.getValue(SensorType.HEART_RATE).address)

        container.forgetSensor(SensorType.HEART_RATE)
        assertNull(container.pairedSensors.value[SensorType.HEART_RATE])

        // The real device is still paired, as it was
        val store = PairedSensorStore(app)
        assertEquals(real, store.get(SensorType.HEART_RATE))
    }

    @Test
    fun `switch off - pair and forget go to the store`() {
        val container = AppContainer(app)
        container.pairSensor(real)
        assertEquals(real, container.pairedSensors.value[SensorType.HEART_RATE])

        container.forgetSensor(SensorType.HEART_RATE)
        assertNull(container.pairedSensorStore.get(SensorType.HEART_RATE))
    }

    @Test
    fun `the settings row writes the flag`() {
        val themed = android.view.ContextThemeWrapper(app, R.style.Theme_Runner)
        val row = LayoutInflater.from(themed).inflate(R.layout.debug_settings_row, null)
        DebugSensors.bind(row)
        val switch = row.findViewById<SwitchMaterial>(R.id.switch_debug_simulated_sensor)

        row.findViewById<android.view.View>(R.id.row_debug_simulated_sensor).performClick()

        assertTrue(switch.isChecked)
        assertTrue(debugPrefs.getBoolean("simulated_hr", false))
    }

    @Test
    fun `the settings row opens the peripheral simulator`() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Runner)
        val row = LayoutInflater.from(activity).inflate(R.layout.debug_settings_row, null)
        DebugSensors.bind(row)

        row.findViewById<android.view.View>(R.id.row_debug_peripheral).performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(PeripheralActivity::class.java.name, started.component?.className)
    }

    @Test
    fun `switch off gives no override`() {
        assertNull(DebugSensors.sensorOverride(app, kotlinx.coroutines.MainScope()))
    }
}

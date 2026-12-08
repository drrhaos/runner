package com.runner.academy.sensor

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BleFootPodSensorTest {

    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `the foot pod gets the RSC packets of the shared device, decoded`() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(PairedSensorStore.PREFS_NAME, Context.MODE_PRIVATE).edit { clear() }
        val store = PairedSensorStore(context)
        listOf(SensorType.HEART_RATE, SensorType.FOOT_POD).forEach {
            store.put(PairedSensor(it, "AA:BB:CC:DD:EE:FF", "Run Pod 2", 1_000L, lastSeenAt = null, batteryPercent = null))
        }
        val link = FakeGattLink()
        val scheduler = FakeLinkScheduler()
        val hub = SensorHub(store, { link }, scheduler, FakeAdapterWatch(), { true }, { true }, { 0L }, { 0L }, scope)
        val pod = BleFootPodSensor(hub, scope)
        val samples = mutableListOf<FootPodSample>()
        pod.samples.onEach { samples += it }.launchIn(scope)
        pod.acquire("devices")

        link.listener!!.onMeasurement(SensorType.HEART_RATE, byteArrayOf(0, 72), 1L)
        // 3.5 m/s, 172 per minute, stride 2.4 m
        link.listener!!.onMeasurement(SensorType.FOOT_POD, byteArrayOf(1, 0x80.toByte(), 3, 172.toByte(), 0xF0.toByte(), 0), 2L)

        assertEquals(listOf(FootPodSample(2L, 3.5, 172, 1.2)), samples)
    }
}

package com.runner.academy.sensor

import android.content.Context
import androidx.core.content.edit
import com.runner.academy.sensor.LinkCommand.Close
import com.runner.academy.sensor.LinkCommand.ConnectDirect
import com.runner.academy.sensor.LinkCommand.EnableNotify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SensorHubTest {

    private val addr = "AA:BB:CC:DD:EE:FF"
    private val other = "11:22:33:44:55:66"
    private val both = setOf(SensorType.HEART_RATE, SensorType.FOOT_POD)

    private lateinit var store: PairedSensorStore
    private val links = mutableListOf<FakeGattLink>()
    private val scheduler = FakeLinkScheduler()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val adapter = FakeAdapterWatch()
    private var bluetoothOn = true
    private val measurements = mutableListOf<Measurement>()
    private val diag = mutableListOf<DeviceDiagEvent>()

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(PairedSensorStore.PREFS_NAME, Context.MODE_PRIVATE).edit { clear() }
        store = PairedSensorStore(context)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun paired(type: SensorType, address: String = addr) =
        PairedSensor(type, address, "Run Pod 2", 1_000L, lastSeenAt = null, batteryPercent = 80)

    private fun hub(): SensorHub = SensorHub(
        store = store,
        newLink = { FakeGattLink().also { links += it } },
        scheduler = scheduler,
        adapter = adapter,
        canConnect = { true },
        bluetoothOn = { bluetoothOn },
        nowMs = { scheduler.nowMs },
        wallMs = { 1_700_000_000_000L },
        scope = scope
    ).also { h ->
        h.measurements.onEach { measurements += it }.launchIn(scope)
        h.diagnostics.onEach { diag += it }.launchIn(scope)
    }

    /** The device of [link] connects and turns on [types]. */
    private fun setUp(link: FakeGattLink, types: Set<SensorType>) {
        link.event(LinkEvent.Connected)
        link.event(LinkEvent.ServicesOk(types))
        types.forEach { link.event(LinkEvent.NotifyEnabled(it)) }
    }

    @Test
    fun `a device paired for two types is one connection with both notifications on`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()

        hub.acquire(SensorType.HEART_RATE, "devices")
        val link = links.single()
        assertEquals(1, link.drain().count { it is ConnectDirect })
        link.event(LinkEvent.Connected)
        link.event(LinkEvent.ServicesOk(both))

        assertEquals(
            listOf(EnableNotify(SensorType.HEART_RATE), EnableNotify(SensorType.FOOT_POD)),
            link.drain().filterIsInstance<EnableNotify>()
        )
        link.event(LinkEvent.NotifyEnabled(SensorType.HEART_RATE))
        link.event(LinkEvent.NotifyEnabled(SensorType.FOOT_POD))
        assertEquals(SensorLink.CONNECTED, hub.status(SensorType.HEART_RATE).value.link)
        assertEquals(SensorLink.CONNECTED, hub.status(SensorType.FOOT_POD).value.link)
    }

    @Test
    fun `leases of either type keep the shared connection`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()
        val heart = hub.acquire(SensorType.HEART_RATE, "workout")
        val pod = hub.acquire(SensorType.FOOT_POD, "workout")
        val link = links.single()
        setUp(link, both)
        link.drain()

        heart.release()
        assertFalse(Close in link.drain())

        pod.release()
        assertTrue(Close in link.drain())
    }

    @Test
    fun `measurements carry their type, battery goes to every entry of the device`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()
        hub.acquire(SensorType.FOOT_POD, "devices")
        val link = links.single()
        setUp(link, both)

        link.listener!!.onMeasurement(SensorType.FOOT_POD, byteArrayOf(1, 2), 5L)
        link.listener!!.onBattery(42)

        assertEquals(listOf(SensorType.FOOT_POD), measurements.map { it.type })
        assertEquals(42, store.get(SensorType.HEART_RATE)!!.batteryPercent)
        assertEquals(42, store.get(SensorType.FOOT_POD)!!.batteryPercent)
        assertEquals(42, hub.status(SensorType.HEART_RATE).value.batteryPercent)
        assertTrue(diag.any { it.types == both && it.event.kind == SensorDiagEvent.Kind.BATTERY })
    }

    @Test
    fun `two devices are two connections`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD, other))
        val hub = hub()

        hub.acquire(SensorType.HEART_RATE, "workout")
        hub.acquire(SensorType.FOOT_POD, "workout")

        assertEquals(2, links.size)
        assertEquals(listOf(ConnectDirect(addr)), links[0].drain().filterIsInstance<ConnectDirect>())
        assertEquals(listOf(ConnectDirect(other)), links[1].drain().filterIsInstance<ConnectDirect>())
    }

    @Test
    fun `forgetting one type of a shared device keeps it for the other`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()
        hub.acquire(SensorType.HEART_RATE, "workout")
        val link = links.single()
        setUp(link, both)
        link.drain()

        store.remove(SensorType.FOOT_POD)

        // Reconnected for the heart rate alone: same device, no new link
        assertEquals(1, links.size)
        assertFalse(link.stopped)
        assertEquals(1, link.drain().count { it is ConnectDirect })
        assertEquals(SensorLink.IDLE, hub.status(SensorType.FOOT_POD).value.link)
    }

    @Test
    fun `forgetting the last type of a device stops its link`() {
        store.put(paired(SensorType.HEART_RATE))
        val hub = hub()
        hub.acquire(SensorType.HEART_RATE, "workout")

        store.remove(SensorType.HEART_RATE)

        assertTrue(links.single().stopped)
    }

    @Test
    fun `a hold off keeps the shared device closed whatever type is leased`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()
        val hold = hub.holdOff(addr)
        hub.acquire(SensorType.FOOT_POD, "devices")
        assertEquals(0, links.single().drain().count { it is ConnectDirect })

        hold.release()
        assertEquals(1, links.single().drain().count { it is ConnectDirect })
    }

    @Test
    fun `a leased type moved onto another device connects it and closes the old one`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD, other))
        val hub = hub()
        hub.acquire(SensorType.FOOT_POD, "workout")
        val (first, second) = links
        assertEquals(0, first.drain().count { it is ConnectDirect })
        assertEquals(1, second.drain().count { it is ConnectDirect })

        store.put(paired(SensorType.FOOT_POD))

        assertTrue(second.stopped)
        assertEquals(1, first.drain().count { it is ConnectDirect })
    }

    @Test
    fun `a device that loses its leased type closes`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()
        hub.acquire(SensorType.FOOT_POD, "workout")
        val link = links.single()
        setUp(link, both)
        link.drain()

        store.put(paired(SensorType.FOOT_POD, other))

        val commands = link.drain()
        assertTrue(Close in commands)
        assertFalse(commands.any { it is ConnectDirect })
        assertEquals(1, links.last().drain().count { it is ConnectDirect })
    }

    @Test
    fun `with nothing paired the status follows the bluetooth switch`() {
        val hub = hub()
        assertTrue(adapter.watching)

        bluetoothOn = false
        adapter.emit(BluetoothStates.STATE_TURNING_OFF)
        assertEquals(SensorLink.BLUETOOTH_OFF, hub.status(SensorType.HEART_RATE).value.link)

        bluetoothOn = true
        adapter.emit(BluetoothStates.STATE_ON)
        assertEquals(SensorLink.IDLE, hub.status(SensorType.HEART_RATE).value.link)
    }

    @Test
    fun `the stored battery and last seen show before the BLE thread gets to them`() {
        store.put(paired(SensorType.HEART_RATE).copy(lastSeenAt = 5_000L))
        scheduler.hold()

        val status = hub().status(SensorType.HEART_RATE).value

        assertEquals(80, status.batteryPercent)
        assertEquals(5_000L, status.lastSeenAt)
    }

    @Test
    fun `a type whose notifications fail shows connecting while the other is connected`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()
        hub.acquire(SensorType.HEART_RATE, "workout")
        val link = links.single()
        link.event(LinkEvent.Connected)
        link.event(LinkEvent.ServicesOk(both))
        link.event(LinkEvent.NotifyEnabled(SensorType.HEART_RATE))
        link.event(LinkEvent.NotifyFailed(SensorType.FOOT_POD))

        assertEquals(SensorLink.CONNECTED, hub.status(SensorType.HEART_RATE).value.link)
        assertEquals(SensorLink.CONNECTING, hub.status(SensorType.FOOT_POD).value.link)
    }

    @Test
    fun `a type the device turned out not to have is idle while the other is connected`() {
        store.put(paired(SensorType.HEART_RATE))
        store.put(paired(SensorType.FOOT_POD))
        val hub = hub()
        hub.acquire(SensorType.FOOT_POD, "workout")
        setUp(links.single(), setOf(SensorType.HEART_RATE))

        assertEquals(SensorLink.CONNECTED, hub.status(SensorType.HEART_RATE).value.link)
        assertEquals(SensorLink.IDLE, hub.status(SensorType.FOOT_POD).value.link)
    }
}

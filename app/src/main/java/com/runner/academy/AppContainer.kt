package com.runner.academy

import android.content.Context
import android.os.SystemClock
import com.runner.academy.data.MetricsBackfill
import com.runner.academy.data.TrainingPlanRepository
import com.runner.academy.data.WorkoutDatabase
import com.runner.academy.data.WorkoutRepository
import com.runner.academy.data.GpsDiagnosticsStore
import com.runner.academy.debug.DebugSensors
import com.runner.academy.sensor.AndroidBle
import com.runner.academy.sensor.BleFootPodSensor
import com.runner.academy.sensor.BleHeartRateSensor
import com.runner.academy.sensor.BleScanner
import com.runner.academy.sensor.FootPodSensor
import com.runner.academy.sensor.HeartRateSensor
import com.runner.academy.sensor.PairedSensor
import com.runner.academy.sensor.PairedSensorStore
import com.runner.academy.sensor.SensorHub
import com.runner.academy.sensor.SensorLease
import com.runner.academy.sensor.SensorOverride
import com.runner.academy.sensor.SensorScanner
import com.runner.academy.sensor.SensorType
import com.runner.academy.sensor.UnavailableFootPodSensor
import com.runner.academy.sensor.UnavailableHeartRateSensor
import com.runner.academy.sensor.UnavailableSensorScanner
import com.runner.academy.service.ActiveWorkoutStore
import com.runner.academy.util.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Manual DI graph for the app. Constructed once on [RunnerApplication].
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /** Work that outlives screens (the metrics pass); lives as long as the process. */
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val database: WorkoutDatabase by lazy { WorkoutDatabase.getDatabase(appContext) }

    val workoutRepository: WorkoutRepository by lazy {
        WorkoutRepository(database, gpsDiagnosticsStore, onDeferredSaved = { ids -> metricsBackfill.start(importedIds = ids) })
    }

    /** Derived metrics of rows saved without them; started on app start and after an import. */
    val metricsBackfill: MetricsBackfill by lazy {
        val activeWorkout = ActiveWorkoutStore(appContext)
        MetricsBackfill(
            database,
            applicationScope,
            isWorkoutActive = { withContext(Dispatchers.IO) { activeWorkout.isWorkoutActive() } }
        )
    }

    val trainingPlanRepository: TrainingPlanRepository by lazy {
        TrainingPlanRepository(
            templateDao = database.workoutTemplateDao(),
            planDao = database.trainingPlanDao(),
            scheduleDao = database.planScheduleDao()
        )
    }

    val userPreferences: UserPreferences by lazy { UserPreferences(appContext) }

    val pairedSensorStore: PairedSensorStore by lazy { PairedSensorStore(appContext) }

    /**
     * The debug build's simulated device (heart rate and foot pod) when its hidden switch is on;
     * always null in release. Replaces the sensors and the pairing. Read once per process, on the first use
     * of a sensor (a small preferences file, cheap on the main thread).
     */
    private val sensorOverride: SensorOverride? by lazy {
        DebugSensors.sensorOverride(appContext, applicationScope)
    }

    /**
     * The paired sensors as screens and the service see them: [pairedSensorStore], or the
     * simulated pairing of the debug sensor (then the store is neither read nor written).
     * Change them with [pairSensor] and [forgetSensor], not through the store.
     */
    val pairedSensors: StateFlow<Map<SensorType, PairedSensor>>
        get() = sensorOverride?.paired ?: pairedSensorStore.changes

    /** Pairs [sensor] (replacing the one of its type); ignored while the debug sensor simulates. */
    fun pairSensor(sensor: PairedSensor) {
        val override = sensorOverride
        if (override != null) override.pair(sensor) else pairedSensorStore.put(sensor)
    }

    /**
     * Rewrites the paired device of [type] with [change] (what a run learned: the foot pod's
     * cadence doubling and calibration), only while it is still the same device; ignored while
     * simulating, like [pairSensor].
     */
    fun updatePairedSensor(type: SensorType, change: (PairedSensor) -> PairedSensor) {
        if (sensorOverride != null) return
        val address = pairedSensorStore.get(type)?.address ?: return
        pairedSensorStore.update(type, address, change)
    }

    /** Forgets the sensor of [type]; while simulating, the simulated one. */
    fun forgetSensor(type: SensorType) {
        val override = sensorOverride
        if (override != null) override.forget(type) else pairedSensorStore.remove(type)
    }

    /** Bluetooth LE and the BLE thread; null on a device without Bluetooth LE. */
    private val androidBle: AndroidBle? by lazy { AndroidBle.createOrNull(appContext) }

    /** The connections to the paired devices, one per device whatever types it serves. */
    private val sensorHub: SensorHub? by lazy {
        val ble = androidBle ?: return@lazy null
        SensorHub(
            store = pairedSensorStore,
            newLink = ble::newLink,
            scheduler = ble.scheduler,
            adapter = ble.adapterWatch(),
            canConnect = ble::canConnect,
            bluetoothOn = { ble.bluetoothOn },
            nowMs = SystemClock::elapsedRealtime,
            wallMs = System::currentTimeMillis,
            scope = applicationScope
        )
    }

    private val bleHeartRateSensor: BleHeartRateSensor? by lazy {
        sensorHub?.let { BleHeartRateSensor(it, applicationScope) }
    }

    /** The paired heart-rate sensor, shared through leases by screens and the workout service. */
    val heartRateSensor: HeartRateSensor
        get() = sensorOverride?.heartRate ?: bleHeartRateSensor ?: UnavailableHeartRateSensor

    private val bleFootPodSensor: BleFootPodSensor? by lazy {
        sensorHub?.let { BleFootPodSensor(it, applicationScope) }
    }

    /** The paired foot pod, shared through leases like [heartRateSensor]. */
    val footPodSensor: FootPodSensor
        get() = sensorOverride?.footPod ?: bleFootPodSensor ?: UnavailableFootPodSensor

    /** Finding and checking a sensor to pair; a probe of the paired device holds the sensor off it. */
    val sensorScanner: SensorScanner by lazy {
        androidBle?.let { ble ->
            BleScanner(ble, holdOff = { address ->
                // The simulated sensor never talks to the device: the real one is not created
                val real = if (sensorOverride == null) sensorHub else null
                real?.holdOff(address) ?: SensorLease {}
            })
        } ?: UnavailableSensorScanner
    }

    val gpsDiagnosticsStore: GpsDiagnosticsStore by lazy {
        GpsDiagnosticsStore(
            dir = java.io.File(appContext.filesDir, GpsDiagnosticsStore.DIRECTORY),
            shareDir = java.io.File(appContext.cacheDir, GpsDiagnosticsStore.SHARE_DIRECTORY)
        )
    }
}

fun Context.appContainer(): AppContainer =
    (applicationContext as RunnerApplication).container

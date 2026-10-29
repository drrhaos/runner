package com.runner.academy.data

import android.location.Location
import com.runner.academy.sensor.HeartRateDisplay
import org.osmdroid.util.GeoPoint

data class WorkoutSession(
    val isTracking: Boolean = false,
    val isPaused: Boolean = false,
    val startTime: Long = 0,
    val pauseTime: Long = 0,
    val totalPauseDuration: Long = 0,
    val currentTime: Long = 0,
    val distance: Float = 0f,
    val avgPace: Float = 0f, // средний темп в минутах на километр
    val currentPace: Float = 0f, // текущий темп в минутах на километр
    val avgSpeed: Float = 0f,
    val currentSpeed: Float = 0f,
    /**
     * What the heart-rate tile shows, refreshed once a second by the service; null: no sensor
     * in this workout (none paired, or the system refused the connected-device service type).
     * Not checkpointed: the heart rate lives in the points.
     */
    val heartRateDisplay: HeartRateDisplay? = null,
    /**
     * The smoothed pace of the current-pace tile, refreshed once a second by the service; null:
     * none yet (the first 15 s after a start, a resume or a restore) or no data. Not
     * checkpointed. [currentPace] stays for the adaptive GPS interval and the checkpoint.
     */
    val livePace: LivePace? = null,
    /**
     * The current segment and its target's verdict from the service's interval engine (the only
     * one of a running workout), refreshed on the 1 s tick; null: a free run, or no tick yet
     * since the start or a restore. Kept over a manual pause (the timer stops). Not checkpointed:
     * the cursor is.
     */
    val interval: IntervalLive? = null,
    val calories: Int = 0,
    val gpsStatus: GpsStatus = GpsStatus.SEARCHING,
    val trackPoints: List<GeoPoint> = emptyList(), // для отображения на карте
    val trackDataPoints: List<TrackPoint> = emptyList(), // для сохранения в JSON
    val rawTrackDataPoints: List<TrackPoint> = emptyList(), // все точки без фильтрации для последующей проверки
    val currentLocation: Location? = null,
    /**
     * The run's frozen stride model ([com.runner.academy.util.StrideModel.serialize]) that bridges
     * dropped stretches by steps; the save path rebuilds the same estimator from it so the saved
     * distance matches the live one. Null when steps are not used in this run.
     */
    val strideModelState: String? = null,
    /**
     * The run's frozen foot-pod calibration factor that bridges dropped stretches by the pod's
     * distance; the save path uses the same one. Null when the run has no foot pod.
     */
    val podFactor: Double? = null,
    /**
     * Step distance already in [distance] that no kept point carries yet (an open silence or
     * false signal, [com.runner.academy.service.GpsLocationProcessor.pendingStepMeters]): saved as
     * the track's tail if the run stops before a fix closes it.
     */
    val openStepMeters: Float = 0f,
    /** [currentTime] minus auto-pauses; the average speed and pace use it. */
    val movingTime: Long = 0,
    val autoPaused: Boolean = false,
    /** Auto-pause has fired at least once in this run, so moving and elapsed time may differ. */
    val everAutoPaused: Boolean = false,
    /** The session clock behind [currentTime] and [movingTime]; the save path stops it. */
    val clock: SessionClockState = SessionClockState()
)

enum class GpsStatus {
    SEARCHING,
    WEAK,
    MEDIUM,
    STRONG,
    FOUND,
    LOST,
    DENIED,
    /**
     * Fixes arrive but are false (spoofing / jamming): the position is not shown and the
     * distance is counted from steps until a good fix returns.
     */
    UNRELIABLE
}

enum class WorkoutState {
    NOT_STARTED,    // 1. не запущена
    RUNNING,        // 2. запущена
    PAUSED,         // 3. пауза
    STOPPED         // 4. остановлена
}

package com.runner.academy.util

import android.location.Location
import android.util.Log
import com.runner.academy.data.LocationSource
import com.runner.academy.data.TrackPoint
import com.runner.academy.data.WorkoutType
import com.runner.academy.data.maxReasonableGpsSpeedMps
import kotlin.math.max

/**
 * Per-run GPS fix filter: decides, fix by fix, what enters the track.
 *
 * One instance per workout, fed every fix in arrival order. Shared by the live path
 * ([com.runner.academy.service.GpsLocationProcessor], used by the tracking service) and the save path ([TrackSanitizer]),
 * so the track shown during the run and the stored one come from the same rules.
 *
 * State:
 *  - [anchor]: the last accepted fix; outlier checks and segment distance are measured from it;
 *  - gap clock: fix time of the last valid fix, accepted or near-duplicate, so standing still
 *    is not a GPS gap (see [GpsFilter.isGapResume]);
 *  - false-signal detector: only explicit violations are dropped (see [Reason]); doubtful
 *    fixes stay. A stretch of dropped fixes that ends with a good fix more than
 *    [GpsFilter.GAP_RESUME_THRESHOLD_MS] after the anchor is bridged
 *    ([Verdict.Accepted.bridgeMeters]); a silence (no usable fixes at all for that long: tunnel,
 *    jamming, GNSS switched off by battery saver) is bridged only with steps, otherwise it
 *    stays a plain gap without distance;
 *  - steps (optional, [stepDistance] + `steps` per fix): with steps a bridge is steps × stride
 *    ([Verdict.Accepted.bridgeFromSteps]), whatever the straight line says — GPS counts where
 *    there is GPS, steps where there is none; without steps a dropped stretch takes the straight
 *    line. See [pendingMeters] for an open episode or silence ([countSilence] while no fix
 *    arrives) and [Verdict.Accepted.leadInMeters] for steps before the first good fix;
 *  - a foot pod (optional, [podFactor] + `podM` per fix) takes the steps' place wherever it has
 *    a reading at both ends: its distance × the run's factor ([Verdict.Accepted.bridgeFromPod]),
 *    unless the steps count clearly more ([POD_TRUST]: the pod went quiet in between).
 *
 * Distance bookkeeping: [countedMeters] = [committedMeters] (what the kept points add up to,
 * see [TrackGeometry.totalDistanceMeters]) + [pendingMeters] (steps over an open episode).
 * It never decreases: a closing bridge or lead-in is at least the pending distance it replaces,
 * so a live display that adds the change of [countedMeters] never counts a stretch twice and
 * never goes back.
 */
class TrackFilter(
    val workoutType: WorkoutType = WorkoutType.EASY_RUN,
    /** Steps → metres for bridges; null (no step sensor / no permission): straight lines only. */
    private val stepDistance: StepDistanceEstimator? = null,
    /** The run's frozen foot-pod calibration: pod metres × this; null without a pod. */
    private val podFactor: Double? = null
) {

    /** Why a fix was dropped. */
    enum class Reason {
        /** No usable position (coordinates, accuracy) or out of order: no signal, not a false one. */
        INVALID,

        /** Too far / too fast from the anchor for an ordinary step. */
        OUTLIER,

        /** [FROZEN_MIN_FIXES] or more consecutive fixes with bit-identical coordinates. */
        FROZEN,

        /** Reported speed above the workout's max reasonable speed. */
        REPORTED_SPEED,

        /** Resume after a gap that the workout's max speed cannot explain (teleport). */
        IMPLAUSIBLE_JUMP
    }

    /** What [process] decided for one fix. */
    sealed interface Verdict {
        /** The fix becomes a track point and the new [anchor]. */
        data class Accepted(
            val location: Location,
            /**
             * Distance added from the previous anchor: the step, or [bridgeMeters] over a dropped
             * stretch; 0 for the first fix and after a plain gap.
             */
            val segmentDistanceMeters: Float,
            /** The fix resumes the track after a break (no solid line from the previous point). */
            val afterGap: Boolean,
            /**
             * Distance from the previous anchor when [afterGap] closes a stretch without GPS:
             * steps × stride when steps are known ([bridgeFromSteps]), else the straight line.
             */
            val bridgeMeters: Float? = null,
            /** [bridgeMeters] came from steps (stored as `source = PEDOMETER`). */
            val bridgeFromSteps: Boolean = false,
            /** [bridgeMeters] came from the foot pod (stored as `source = FOOT_POD`). */
            val bridgeFromPod: Boolean = false,
            /**
             * On the first fix after a false start: distance run by steps before it (the track
             * itself begins here). Not part of [segmentDistanceMeters].
             */
            val leadInMeters: Float? = null
        ) : Verdict {
            /**
             * The track point for this fix, built from [from] (the raw point, or a stored point
             * when re-sanitizing): position from [location], steps / cadence / time from [from].
             * The one mapping shared by the live and the save path, so both store the same:
             *  - [bridgeMeters] on a bridge, the [leadInMeters] on the [firstPoint] of the track
             *    (see [TrackGeometry.leadInMeters]); a value already stored on [from] is kept;
             *  - `source = PEDOMETER` / `FOOT_POD` when the bridge came from steps / the pod.
             */
            fun toTrackPoint(from: TrackPoint, firstPoint: Boolean): TrackPoint = from.copy(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracy = location.accuracy,
                speed = location.speed,
                // A fix without altitude stays without one (never 0.0, see knownAltitude)
                altitude = if (location.hasAltitude()) location.altitude else null,
                afterGap = afterGap,
                bridgeMeters = when {
                    afterGap -> bridgeMeters ?: from.bridgeMeters
                    firstPoint -> leadInMeters ?: from.bridgeMeters
                    else -> null
                },
                source = when {
                    bridgeFromPod -> LocationSource.FOOT_POD.name
                    bridgeFromSteps -> LocationSource.PEDOMETER.name
                    else -> from.source.ifBlank { LocationSource.GPS.name }
                }
            )
        }

        /** Valid but closer than [GpsFilter.MIN_POINT_DISTANCE_METERS]: moves the gap clock only. */
        data object NearDuplicate : Verdict

        /**
         * The fix is dropped. With [retractStart] the only track point so far (the start) was part
         * of the false signal and must be removed too: the track begins at the first good fix.
         */
        data class Rejected(val reason: Reason, val retractStart: Boolean = false) : Verdict
    }

    /** Last accepted fix, null before the first one (or after a retracted start). */
    var anchor: Location? = null
        private set

    /**
     * True while fixes keep coming but are dropped as a false signal (spoofing / jamming), from
     * the first explicit violation (or [FALSE_SIGNAL_MIN_OUTLIERS] outliers in a row) until a
     * fix is accepted again.
     */
    var inFalseSignal: Boolean = false
        private set

    /** Sum of what the kept points add: segments, bridges and the lead-in. */
    var committedMeters: Float = 0f
        private set

    /**
     * Step distance of the open false-signal episode or silence, not yet in a kept point. Grows
     * (never shrinks) while it lasts and is replaced by the closing bridge or lead-in. Counted
     * only once the stretch is long enough to close as a bridge
     * ([GpsFilter.GAP_RESUME_THRESHOLD_MS] without a valid fix), or before the first good fix.
     */
    var pendingMeters: Float = 0f
        private set

    /** Distance counted so far: [committedMeters] + [pendingMeters]; never decreases. */
    val countedMeters: Float get() = committedMeters + pendingMeters

    private var lastValidFixTimeMs: Long? = null
    private var acceptedCount = 0

    // Steps and the pod
    private var anchorSteps: Int? = null
    private var anchorPodM: Float? = null
    /** [pendingMeters] came from the pod. */
    private var pendingByPod = false
    /** A false signal before the first good fix: its rejected fixes count steps as pending. */
    private var leadInBeforeFirstFix = false
    /** Monotonic time (see [monotonicMs]) of the anchor, for the mean cadence of a silence. */
    private var anchorClockMs: Long? = null
    /** The run was paused since the anchor: the straight line to the next fix crosses the pause. */
    private var pausedSinceAnchor = false
    private var startLeadInMeters = 0f

    // Since the gap clock last moved
    private var droppedSinceValid = 0
    private var silenceSinceValid = false
    private var consecutiveOutliers = 0

    // Every usable fix, dropped or not
    private var lastUsableTimeMs: Long? = null
    /** Monotonic time of the last usable fix: the silence clock of [countSilence]. */
    private var lastUsableClockMs: Long? = null
    private var lastUsableLat = Double.NaN
    private var lastUsableLon = Double.NaN
    private var identicalRun = 0

    /**
     * Starts a new run. [anchor] continues an interrupted one (checkpoint restore): the gap
     * is then measured from the anchor's own fix time; [anchorSteps] and [anchorPodM] are the
     * steps and the pod's distance at it and [pendingMeters] the step distance of an episode
     * already counted before the interruption.
     */
    fun reset(anchor: Location? = null, anchorSteps: Int? = null, pendingMeters: Float = 0f, anchorPodM: Float? = null) {
        this.anchor = anchor
        this.anchorSteps = anchorSteps
        this.anchorPodM = anchorPodM
        pendingByPod = false
        this.pendingMeters = pendingMeters.coerceAtLeast(0f)
        committedMeters = 0f
        leadInBeforeFirstFix = anchor == null && pendingMeters > 0f
        startLeadInMeters = 0f
        acceptedCount = if (anchor != null) 1 else 0
        lastValidFixTimeMs = null
        inFalseSignal = false
        droppedSinceValid = 0
        silenceSinceValid = false
        consecutiveOutliers = 0
        lastUsableTimeMs = anchor?.time
        // The silence clock restarts at the first tick: the time the run was interrupted is not run
        lastUsableClockMs = null
        anchorClockMs = null
        pausedSinceAnchor = false
        lastUsableLat = Double.NaN
        lastUsableLon = Double.NaN
        identicalRun = 0
    }

    /**
     * @param forceGapResume The fix re-anchors the track even without a time gap (the session
     *   was [com.runner.academy.data.GpsStatus.LOST], or a stored point is flagged after a gap).
     * @param steps Steps since the workout start at this fix; null without a step sensor.
     * @param cadence Steps/min around this fix, if known.
     * @param podM The foot pod's raw distance since the workout start at this fix; null without one.
     */
    fun process(
        location: Location,
        forceGapResume: Boolean = false,
        steps: Int? = null,
        cadence: Float? = null,
        podM: Float? = null
    ): Verdict {
        val verdict = decide(location, forceGapResume, steps, cadence, podM)
        if (verdict is Verdict.Rejected && verdict.reason != Reason.INVALID) {
            updatePending(location.time, steps, cadence, podM)
        }
        return verdict
    }

    private fun decide(location: Location, forceGapResume: Boolean, steps: Int?, cadence: Float?, podM: Float?): Verdict {
        val previous = anchor
        if (!GpsFilter.isUsableFix(location) || (previous != null && location.time < previous.time)) {
            return Verdict.Rejected(Reason.INVALID)
        }
        noteUsable(location)

        if (identicalRun >= FROZEN_MIN_FIXES) {
            // The start is retracted only while it is the sole track point and part of the frozen run
            val retract = acceptedCount == 1 && previous != null &&
                previous.latitude == location.latitude && previous.longitude == location.longitude
            if (retract) {
                anchor = null
                anchorSteps = null
                anchorPodM = null
                acceptedCount = 0
                lastValidFixTimeMs = null
                // A lead-in counted on the retracted start goes back to pending, not away
                committedMeters -= startLeadInMeters
                pendingMeters = max(pendingMeters, startLeadInMeters)
                startLeadInMeters = 0f
            }
            return drop(Reason.FROZEN, retractStart = retract)
        }

        val maxSpeedMps = workoutType.maxReasonableGpsSpeedMps()
        if (location.hasSpeed() && location.speed > maxSpeedMps) return drop(Reason.REPORTED_SPEED)

        val gapResume = GpsFilter.isGapResume(previous, location, forceGapResume, lastValidFixTimeMs)
        if (gapResume && previous != null &&
            location.distanceTo(previous) > GpsFilter.maxPlausibleDistanceMeters(previous, location, maxSpeedMps)
        ) {
            return drop(Reason.IMPLAUSIBLE_JUMP)
        }

        val filtered = GpsFilter.filterGpsOutlier(
            location,
            previous,
            maxSpeedMps,
            forceGapResume = gapResume,
            lastValidFixTimeMs = lastValidFixTimeMs
        ) ?: return drop(Reason.OUTLIER)

        // Close points refresh the gap clock so slow jogging doesn't look like a GPS outage
        if (!gapResume && previous != null &&
            filtered.distanceTo(previous) < GpsFilter.MIN_POINT_DISTANCE_METERS
        ) {
            markValid(location.time)
            return Verdict.NearDuplicate
        }

        val stepMeters = previous?.let { filtered.distanceTo(it) } ?: 0f
        // After a pause the straight line from the anchor crosses the pause: not run
        val straightMeters = if (pausedSinceAnchor) 0f else stepMeters
        // Fixes kept coming but were dropped: bridge the stretch. A short bridge (back where the
        // track stopped, e.g. a receiver that pins the position while standing) is an ordinary step.
        val closesDroppedStretch = gapResume && previous != null && droppedSinceValid > 0 && !silenceSinceValid
        val reckoned = if (gapResume && previous != null) {
            reckonedSince(previous, steps, podM, location.time, cadence)
        } else {
            null
        }
        // Step distance already counted live (pendingMeters) stays counted
        val byStepsMeters = max(reckoned?.meters ?: 0f, pendingMeters)
        val stepsKnown = reckoned != null || pendingMeters > 0f
        // From the closing fix when it has one, which the save path sees too
        val byPod = reckoned?.byPod ?: pendingByPod
        // With steps (or the pod) any stretch without GPS (dropped or silent) is bridged by them
        // alone: the straight line from a stale or wrong anchor is no distance run. Without them a
        // dropped stretch takes the straight line and a silence stays a plain gap
        val bridgeLength = when {
            !gapResume || previous == null -> 0f
            stepsKnown -> byStepsMeters
            closesDroppedStretch -> straightMeters
            else -> 0f
        }
        val bridge = gapResume && previous != null && when {
            stepsKnown -> max(byStepsMeters, straightMeters) > MIN_BRIDGE_METERS
            else -> closesDroppedStretch && straightMeters > MIN_BRIDGE_METERS
        }
        val bridgeFromSteps = bridge && stepsKnown && !byPod
        val bridgeFromPod = bridge && stepsKnown && byPod
        val afterGap = gapResume && previous != null && (bridge || !closesDroppedStretch || pausedSinceAnchor)
        val segment = when {
            previous == null -> 0f
            bridge -> bridgeLength
            !afterGap -> stepMeters
            else -> 0f // No phantom distance across a GPS gap
        }
        // Steps before the first good fix (a false start, or GPS still warming up): the same on
        // the live and the save path, which both see the fix's steps
        val leadIn = if (previous == null) {
            max(reckonedSinceStart(steps, cadence, podM)?.meters ?: 0f, pendingMeters).takeIf { it > MIN_BRIDGE_METERS }
        } else {
            null
        }
        anchor = filtered
        anchorClockMs = location.monotonicMs()
        pausedSinceAnchor = false
        anchorSteps = steps
        anchorPodM = podM
        acceptedCount++
        committedMeters += segment + (leadIn ?: 0f)
        if (previous == null) startLeadInMeters = leadIn ?: 0f
        pendingMeters = 0f
        pendingByPod = false
        leadInBeforeFirstFix = false
        markValid(location.time)
        return Verdict.Accepted(
            filtered,
            segment,
            afterGap,
            bridgeMeters = if (bridge) bridgeLength else null,
            bridgeFromSteps = bridgeFromSteps,
            bridgeFromPod = bridgeFromPod,
            leadInMeters = leadIn
        )
    }

    /**
     * A clock tick while no fix arrives (the tracking service calls it every second): during a
     * silence — no usable fix for [GpsFilter.GAP_RESUME_THRESHOLD_MS] — or before the first good
     * fix, counts the step (or pod) distance into [pendingMeters]. Without either it does
     * nothing. [nowMs] is on the fixes' clock (wall time).
     */
    fun countSilence(nowMs: Long, steps: Int?, cadence: Float?, podM: Float? = null) {
        if ((stepDistance == null || steps == null) && (podFactor == null || podM == null)) return
        val previous = anchor
        val reckoned = if (previous == null) {
            reckonedSinceStart(steps, cadence, podM)
        } else {
            // First tick after a reset or resume: the silence clock starts here
            val lastUsable = lastUsableClockMs ?: run { lastUsableClockMs = nowMs; return }
            if (nowMs - lastUsable < GpsFilter.GAP_RESUME_THRESHOLD_MS) return
            val spanMs = anchorClockMs?.takeIf { !pausedSinceAnchor }?.let { nowMs - it }
            prefer(podMetersSince(podM, anchorPodM), stepsMeters(steps, spanMs, cadence))
        } ?: return
        // Gated like a bridge, so what is shown is what the closing fix stores
        addPending(reckoned)
    }

    /**
     * The run resumes after a pause: the silence clock restarts, and the next fix is not
     * bridged by the straight line across the pause (steps only, which skip the pause).
     */
    fun onResume() {
        lastUsableClockMs = null
        if (anchor != null) pausedSinceAnchor = true
    }

    /** Counts the open episode's step distance, see [pendingMeters]. */
    private fun updatePending(timeMs: Long, steps: Int?, cadence: Float?, podM: Float?) {
        if (!inFalseSignal) return
        val previous = anchor
        val reckoned = if (previous == null) {
            if (!leadInBeforeFirstFix) return
            reckonedSinceStart(steps, cadence, podM)
        } else {
            val lastValid = max(previous.time, lastValidFixTimeMs ?: previous.time)
            if (timeMs - lastValid < GpsFilter.GAP_RESUME_THRESHOLD_MS) return
            reckonedSince(previous, steps, podM, timeMs, cadence)
        } ?: return
        addPending(reckoned)
    }

    private fun addPending(reckoned: Reckoned) {
        if (reckoned.meters <= MIN_BRIDGE_METERS || reckoned.meters <= pendingMeters) return
        pendingMeters = reckoned.meters
        pendingByPod = reckoned.byPod
    }

    /** Distance run without GPS, and whether the pod (not steps) gave it. */
    private class Reckoned(val meters: Float, val byPod: Boolean)

    /** The pod's distance since the anchor at a fix at [timeMs], else steps × stride. */
    private fun reckonedSince(from: Location, steps: Int?, podM: Float?, timeMs: Long, cadence: Float?): Reckoned? =
        prefer(podMetersSince(podM, anchorPodM), stepsMetersSince(from, steps, timeMs, cadence))

    /** The pod's distance since the workout start, else steps × stride. */
    private fun reckonedSinceStart(steps: Int?, cadence: Float?, podM: Float?): Reckoned? =
        prefer(podMetersSince(podM, 0f)?.takeIf { it > 0f }, stepsMetersSinceStart(steps, cadence))

    /** The pod's metres unless the steps' are clearly more ([POD_TRUST]); either alone as it is. */
    private fun prefer(podMeters: Float?, stepsMeters: Float?): Reckoned? = when {
        podMeters != null && (stepsMeters == null || podMeters >= stepsMeters * POD_TRUST) -> Reckoned(podMeters, byPod = true)
        stepsMeters != null -> Reckoned(stepsMeters, byPod = false)
        else -> null
    }

    /** Pod metres from [since] to [podM] × the run's factor; null without the pod at both ends. */
    private fun podMetersSince(podM: Float?, since: Float?): Float? {
        val factor = podFactor ?: return null
        val delta = (podM ?: return null) - (since ?: return null)
        return if (delta < 0f) null else (delta * factor).toFloat()
    }

    /** Steps × stride from [from] (the anchor) to a fix at [timeMs], at the stretch's mean cadence. */
    private fun stepsMetersSince(from: Location, steps: Int?, timeMs: Long, cadence: Float?): Float? =
        stepsMeters(steps, (timeMs - from.time).takeIf { !pausedSinceAnchor }, cadence)

    /**
     * Steps × stride since the anchor, at the mean cadence over [spanMs] (null: across a pause,
     * use the sensor's [cadence]).
     */
    private fun stepsMeters(steps: Int?, spanMs: Long?, cadence: Float?): Float? {
        val estimator = stepDistance ?: return null
        val delta = (steps ?: return null) - (anchorSteps ?: return null)
        if (delta < 0) return null
        val meanCadence = if (spanMs != null && spanMs >= MIN_MEAN_CADENCE_SPAN_MS) delta * 60_000f / spanMs else cadence
        return estimator.distanceMeters(delta, meanCadence)
    }

    /** Steps × stride since the workout start (steps count from 0 there). */
    private fun stepsMetersSinceStart(steps: Int?, cadence: Float?): Float? {
        val estimator = stepDistance ?: return null
        val total = steps ?: return null
        if (total <= 0) return null
        return estimator.distanceMeters(total, cadence)
    }

    private fun noteUsable(location: Location) {
        val lastTime = lastUsableTimeMs
        if (lastTime != null && location.time - lastTime >= GpsFilter.GAP_RESUME_THRESHOLD_MS) {
            silenceSinceValid = true
        }
        lastUsableTimeMs = max(location.time, lastTime ?: location.time)
        lastUsableClockMs = max(location.monotonicMs(), lastUsableClockMs ?: Long.MIN_VALUE)
        val identical = location.latitude == lastUsableLat && location.longitude == lastUsableLon
        identicalRun = if (identical) identicalRun + 1 else 1
        lastUsableLat = location.latitude
        lastUsableLon = location.longitude
    }

    private fun drop(reason: Reason, retractStart: Boolean = false): Verdict.Rejected {
        droppedSinceValid++
        consecutiveOutliers = if (reason == Reason.OUTLIER) consecutiveOutliers + 1 else 0
        if (reason != Reason.OUTLIER || consecutiveOutliers >= FALSE_SIGNAL_MIN_OUTLIERS) {
            if (!inFalseSignal) Log.w(TAG, "False GPS signal: $reason")
            inFalseSignal = true
            if (anchor == null) leadInBeforeFirstFix = true
        }
        return Verdict.Rejected(reason, retractStart)
    }

    private fun markValid(fixTimeMs: Long) {
        lastValidFixTimeMs = fixTimeMs
        droppedSinceValid = 0
        silenceSinceValid = false
        consecutiveOutliers = 0
        inFalseSignal = false
    }

    /**
     * The clock of [countSilence] ticks: elapsedRealtime of the fix (monotonic, comparable with
     * `SystemClock.elapsedRealtime()`), or its time when it has none (stored points, tests).
     */
    private fun Location.monotonicMs(): Long =
        if (elapsedRealtimeNanos > 0) elapsedRealtimeNanos / 1_000_000L else time

    companion object {
        /**
         * A pod bridge shorter than this share of the steps' is a pod that went quiet in the
         * gap (it counts at most 5 s of a silence): the steps bridge instead.
         */
        const val POD_TRUST = 0.7f

        private const val TAG = "TrackFilter"

        /** Real receivers jitter: this many identical fixes in a row are a replayed / frozen position. */
        const val FROZEN_MIN_FIXES = 3

        /** Ordinary outliers in a row that count as a false-signal episode (single ones are multipath). */
        const val FALSE_SIGNAL_MIN_OUTLIERS = 3

        /** A dropped stretch that ends this close to where the track stopped is not drawn as a bridge. */
        const val MIN_BRIDGE_METERS = 25f

        /** Shorter stretches use the sensor's cadence instead of steps / time. */
        private const val MIN_MEAN_CADENCE_SPAN_MS = 5_000L
    }
}

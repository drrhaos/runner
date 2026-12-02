package com.runner.academy.debug

import kotlin.math.roundToInt
import kotlin.math.sin

/** Simulated heartbeats: the RR intervals at a heart rate, with a little variability. */
class BeatClock {

    /** The next beat, ms on the caller's clock. */
    private var nextBeatMs = 0L
    private var beatIndex = 0

    /** The beats up to [tMs] since the last call at [bpm]; none without contact (null). */
    fun beatsUntil(tMs: Long, bpm: Int?): List<Int> {
        if (bpm == null) {
            nextBeatMs = tMs
            return emptyList()
        }
        if (nextBeatMs < tMs - MAX_CATCH_UP_MS) nextBeatMs = tMs
        val beats = mutableListOf<Int>()
        while (nextBeatMs <= tMs) {
            val rr = (60_000.0 / bpm + JITTER_MS * sin(beatIndex++ * 2.4)).roundToInt()
            beats += rr
            nextBeatMs += rr
        }
        return beats
    }

    private companion object {
        const val JITTER_MS = 15.0

        /** After a silent stretch the beats start again from now, not all at once. */
        const val MAX_CATCH_UP_MS = 2_000L
    }
}

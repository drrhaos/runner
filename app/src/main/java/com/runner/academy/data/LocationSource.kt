package com.runner.academy.data

/**
 * Source of an individual track point (persisted in JSON). [estimated]: a bridge of that source
 * has an estimated distance (records mark it «≈», the map draws it dashed).
 */
enum class LocationSource(val estimated: Boolean = false) {
    GPS,
    NETWORK,
    PEDOMETER(estimated = true),
    /** A bridge whose distance came from the foot pod's speed. */
    FOOT_POD(estimated = true),
    NONE,
    MANUAL;

    companion object {
        /** Whether a stored source name is an estimated one; unknown names are not. */
        fun isEstimated(name: String): Boolean = entries.any { it.name == name && it.estimated }
    }
}

package com.runner.academy.data

/** Source of an individual track point (persisted in JSON). */
enum class LocationSource {
    GPS,
    NETWORK,
    PEDOMETER,
    /** A bridge whose distance came from the foot pod's speed. */
    FOOT_POD,
    NONE,
    MANUAL
}

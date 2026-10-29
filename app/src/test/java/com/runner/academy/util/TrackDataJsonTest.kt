package com.runner.academy.util

import com.runner.academy.data.ElevationSource
import com.runner.academy.data.LocationSource
import com.runner.academy.data.PauseInterval
import com.runner.academy.data.PauseKind
import com.runner.academy.data.TrackData
import com.runner.academy.data.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TrackDataJsonTest {

    private fun track(points: List<TrackPoint>) = TrackData(points, 1f, 1L, 1f, 1f, 0L, 1L)

    @Test
    fun `release 2 fields survive a round trip`() {
        val points = listOf(
            TrackPoint(55.0, 37.0, 1L, 5f, 3f, 150.0, bridgeMeters = 120f, steps = 130, cadence = 172f),
            TrackPoint(
                55.01, 37.0, 2L, 5f, 3f, 150.0,
                afterGap = true,
                source = LocationSource.PEDOMETER.name,
                bridgeMeters = 980f,
                steps = 1_000,
                cadence = 170.5f,
                tailMeters = 240f
            )
        )

        val parsed = TrackDataJson.parse(TrackDataJson.toJson(track(points)))!!

        assertEquals(points, parsed.points)
    }

    @Test
    fun `old tracks without the optional fields read as null`() {
        val json = """{"points":[{"latitude":55.0,"longitude":37.0,"timestamp":1}],
            "total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,"start_time":0}"""

        val point = TrackDataJson.parse(json)!!.points.single()

        assertNull(point.bridgeMeters)
        assertNull(point.steps)
        assertNull(point.cadence)
    }

    @Test
    fun `release 3 track fields survive a round trip`() {
        val pauses = listOf(PauseInterval(10L, 70L, PauseKind.AUTO), PauseInterval(100L, 160L, PauseKind.MANUAL))
        val track = track(listOf(TrackPoint(55.0, 37.0, 1L, 5f, 3f, 150.0))).copy(
            pauses = pauses,
            timeSynthetic = true,
            elevationSource = ElevationSource.FILE
        )

        val json = TrackDataJson.toJson(track)
        val parsed = TrackDataJson.parse(json)!!

        assertTrue(json.contains("\"pauses\"") && json.contains("\"time_synthetic\"") && json.contains("\"elevation_source\""))
        assertEquals(track, parsed)
    }

    @Test
    fun `the pressure altitude of a point survives a round trip, a missing one stays null`() {
        val points = listOf(
            TrackPoint(55.0, 37.0, 1L, 5f, 3f, 150.0, baroM = 112.25f),
            TrackPoint(55.01, 37.0, 2L, 5f, 3f, 150.0)
        )

        val json = TrackDataJson.toJson(track(points))
        val parsed = TrackDataJson.parse(json)!!

        assertTrue(json.contains("\"baro_m\":112.25"))
        assertEquals(points, parsed.points)
        assertNull(parsed.points[1].baroM)
    }

    @Test
    fun `the heart rate of a point survives a round trip, a missing one stays null`() {
        val points = listOf(
            TrackPoint(55.0, 37.0, 1L, 5f, 3f, 150.0, heartRate = 152),
            TrackPoint(55.01, 37.0, 2L, 5f, 3f, 150.0)
        )

        val json = TrackDataJson.toJson(track(points))
        val parsed = TrackDataJson.parse(json)!!

        assertTrue(json.contains("\"hr\":152"))
        assertFalse(json.contains("\"hr\":null"))
        assertEquals(points, parsed.points)
        assertNull(parsed.points[1].heartRate)
    }

    @Test
    fun `an implausible stored heart rate reads as none`() {
        val json = """{"points":[{"latitude":55.0,"longitude":37.0,"timestamp":1,"hr":0},
            {"latitude":55.0,"longitude":37.0,"timestamp":2,"hr":300},
            {"latitude":55.0,"longitude":37.0,"timestamp":3,"hr":151}],
            "total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,"start_time":0}"""

        assertEquals(listOf(null, null, 151), TrackDataJson.parse(json)!!.points.map { it.heartRate })
    }

    @Test
    fun `an old track without heart rate reads as null`() {
        val json = """{"points":[{"latitude":55.0,"longitude":37.0,"timestamp":1}],
            "total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,"start_time":0}"""

        val parsed = TrackDataJson.parse(json)!!

        assertNull(parsed.points.single().heartRate)
        assertFalse(TrackDataJson.toJson(parsed).contains("\"hr\""))
    }

    @Test
    fun `step length, sensor speed and RR intervals survive a round trip`() {
        val points = listOf(
            TrackPoint(55.0, 37.0, 1L, 5f, 3f, 150.0, stepM = 1.12f, podMps = 3.4f, podM = 812.5f, rr = listOf(412, 405)),
            TrackPoint(55.01, 37.0, 2L, 5f, 3f, 150.0, source = LocationSource.FOOT_POD.name)
        )

        val json = TrackDataJson.toJson(track(points))
        val parsed = TrackDataJson.parse(json)!!

        assertTrue(json.contains("\"step_m\":1.12"))
        assertTrue(json.contains("\"pod_mps\":3.4"))
        assertTrue(json.contains("\"pod_m\":812.5"))
        assertTrue(json.contains("\"rr\":[412,405]"))
        assertFalse(json.contains("\"rr\":null"))
        assertEquals(points, parsed.points)
    }

    @Test
    fun `an old track without the sensor fields reads as null`() {
        val json = """{"points":[{"latitude":55.0,"longitude":37.0,"timestamp":1}],
            "total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,"start_time":0}"""

        val point = TrackDataJson.parse(json)!!.points.single()

        assertNull(point.stepM)
        assertNull(point.podMps)
        assertNull(point.podM)
        assertNull(point.rr)
    }

    @Test
    fun `junk in a stored RR list is dropped, an empty list reads as none`() {
        val json = """{"points":[{"latitude":55.0,"longitude":37.0,"timestamp":1,"rr":[410,"x",null,{}, 398]},
            {"latitude":55.0,"longitude":37.0,"timestamp":2,"rr":[]},
            {"latitude":55.0,"longitude":37.0,"timestamp":3,"rr":"410"}],
            "total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,"start_time":0}"""

        assertEquals(listOf(listOf(410, 398), null, null), TrackDataJson.parse(json)!!.points.map { it.rr })
    }

    @Test
    fun `old tracks without the release 3 fields read as null`() {
        val json = """{"points":[{"latitude":55.0,"longitude":37.0,"timestamp":1}],
            "total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,"start_time":0}"""

        val parsed = TrackDataJson.parse(json)!!

        assertNull(parsed.pauses)
        assertNull(parsed.timeSynthetic)
        assertNull(parsed.elevationSource)
        assertNull(parsed.points.single().baroM)
        assertFalse(TrackDataJson.toJson(parsed).contains("pauses"))
        assertFalse(TrackDataJson.toJson(parsed).contains("baro_m"))
    }

    @Test
    fun `a pause without a kind reads as auto`() {
        val json = """{"points":[],"total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,
            "start_time":0,"pauses":[{"start":5,"end":9}]}"""

        assertEquals(listOf(PauseInterval(5L, 9L, PauseKind.AUTO)), TrackDataJson.parse(json)!!.pauses)
    }

    @Test
    fun `a pause kind is stored by name`() {
        val json = TrackDataJson.toJson(track(emptyList()).copy(pauses = listOf(PauseInterval(1L, 2L, PauseKind.MANUAL))))

        assertTrue(json.contains("\"kind\":\"MANUAL\""))
    }

    @Test
    fun `an unknown or null pause kind reads as auto`() {
        val json = """{"points":[],"total_distance":0,"total_duration":0,"avg_speed":0,"max_speed":0,
            "start_time":0,"pauses":[{"start":1,"end":2,"kind":"SENSOR"},{"start":3,"end":4,"kind":null}]}"""

        val pauses = TrackDataJson.parse(json)!!.pauses!!

        assertEquals(listOf(PauseInterval(1L, 2L, PauseKind.AUTO), PauseInterval(3L, 4L, PauseKind.AUTO)), pauses)
        assertEquals(listOf(PauseKind.AUTO, PauseKind.AUTO), pauses.map { it.kind })
    }

    @Test
    fun `a pause kind round-trips through a plain Gson`() {
        val gson = com.google.gson.Gson()
        val pause = PauseInterval(1L, 2L, PauseKind.MANUAL)

        assertEquals(pause, gson.fromJson(gson.toJson(pause), PauseInterval::class.java))
        assertEquals(PauseKind.AUTO, gson.fromJson("""{"kind":"???"}""", PauseInterval::class.java).kind)
    }
}

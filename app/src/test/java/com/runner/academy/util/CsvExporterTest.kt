package com.runner.academy.util

import androidx.test.core.app.ApplicationProvider
import com.runner.academy.R
import com.runner.academy.data.Workout
import com.runner.academy.data.WorkoutType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CsvExporterTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun workout(
        avgCadence: Float? = null,
        elevationGain: Float? = null,
        elevationLoss: Float? = null,
        notes: String? = null
    ) = Workout(
        date = Date(1_800_000_000_000L),
        distance = 5f,
        duration = 1_800_000L,
        movingDuration = 1_710_000L,
        avgPace = 5.7f,
        calories = 300,
        notes = notes,
        type = WorkoutType.EASY_RUN,
        elevationGain = elevationGain,
        elevationLoss = elevationLoss,
        avgCadence = avgCadence
    )

    private val utf8BomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    private fun rows(vararg workouts: Workout): List<List<String>> =
        CsvExporter.exportWorkoutsToCsv(workouts.toList(), context)
            .removePrefix("\uFEFF")
            .trimEnd('\n')
            .split('\n')
            .map { it.split(',') }

    @Test
    fun `the header names the release 3 columns and matches the rows`() {
        val (header, row) = rows(workout(avgCadence = 171.6f, elevationGain = 42.4f, elevationLoss = 40.6f, notes = "n"))

        assertEquals(
            listOf(
                "Date", "Time", "Workout type", "Distance (km)", "Duration (min)", "Pace (min/km)", "Calories",
                "Moving time (min)", "Elevation gain (m)", "Elevation loss (m)", "Cadence (spm)", "Notes"
            ),
            header
        )
        assertEquals(header.size, row.size)
        assertEquals("28.50", row[7])
        assertEquals("42", row[8])
        assertEquals("41", row[9])
        assertEquals("172", row[10])
        assertEquals("n", row[11])
    }

    private fun statistics(
        averageCadence: Float?,
        workoutsByType: Map<WorkoutType, Int> = emptyMap(),
        distanceByType: Map<WorkoutType, Float> = emptyMap()
    ) = CsvExporter.exportStatisticsToCsv(
        totalWorkouts = 2, totalDistance = 10f, totalDuration = 3_600_000L, totalCalories = 600,
        averagePace = 6f, averageDistance = 5f, averageDuration = 1_800_000L, bestPace = 5.5f,
        longestDistance = 6f, longestDuration = 2_000_000L, workoutsByType = workoutsByType,
        distanceByType = distanceByType, averageCadence = averageCadence, context = context
    )

    @Test
    fun `the statistics carry the average cadence only when some workout has it`() {
        assertTrue(statistics(168.4f).lines().contains("Average cadence (spm),168"))
        assertTrue(statistics(null).lines().none { it.startsWith("Average cadence") })
    }

    @Test
    fun `missing metrics are empty cells, not zero`() {
        val (header, row) = rows(workout())

        assertEquals(header.size, row.size)
        assertEquals(listOf("", "", ""), row.subList(8, 11))
        assertTrue(row[0].matches(Regex("""\d{4}-\d{2}-\d{2}""")))
        assertTrue(row[1].matches(Regex("""\d{2}:\d{2}""")))
    }

    @Test
    fun `workouts csv starts with a single UTF-8 BOM for empty and non-empty lists`() {
        val header = context.getString(R.string.csv_header)

        val emptyCsv = CsvExporter.exportWorkoutsToCsv(emptyList(), context)
        assertEquals("\uFEFF$header", emptyCsv)
        assertArrayEquals(utf8BomBytes, emptyCsv.toByteArray(Charsets.UTF_8).copyOfRange(0, 3))

        val nonEmptyCsv = CsvExporter.exportWorkoutsToCsv(listOf(workout(notes = "steady")), context)
        assertTrue(nonEmptyCsv.startsWith("\uFEFF"))
        assertEquals(1, nonEmptyCsv.count { it == '\uFEFF' })
        assertTrue(nonEmptyCsv.removePrefix("\uFEFF").startsWith(header))
    }

    @Test
    fun `statistics csv starts with a single UTF-8 BOM and keeps the type breakdown`() {
        val header = context.getString(R.string.csv_statistics_header)
        val breakdownHeader = context.getString(R.string.csv_breakdown_header)
        val csv = statistics(
            averageCadence = 168.4f,
            workoutsByType = mapOf(WorkoutType.EASY_RUN to 2),
            distanceByType = mapOf(WorkoutType.EASY_RUN to 10f)
        )

        assertTrue(csv.startsWith("\uFEFF$header"))
        assertEquals(1, csv.count { it == '\uFEFF' })
        assertArrayEquals(utf8BomBytes, csv.toByteArray(Charsets.UTF_8).copyOfRange(0, 3))
        assertTrue(csv.contains(breakdownHeader))
    }

    @Test
    @Config(sdk = [28], qualifiers = "zh-rCN")
    fun `localized chinese csv headers follow a single UTF-8 BOM`() {
        val workoutsCsv = CsvExporter.exportWorkoutsToCsv(emptyList(), context)
        assertEquals("\uFEFF${context.getString(R.string.csv_header)}", workoutsCsv)
        assertEquals(1, workoutsCsv.count { it == '\uFEFF' })
        assertTrue(workoutsCsv.startsWith("\uFEFF日期,"))
        assertArrayEquals(utf8BomBytes, workoutsCsv.toByteArray(Charsets.UTF_8).copyOfRange(0, 3))

        val statsCsv = statistics(
            averageCadence = 168.4f,
            workoutsByType = mapOf(WorkoutType.EASY_RUN to 2),
            distanceByType = mapOf(WorkoutType.EASY_RUN to 10f)
        )
        assertTrue(statsCsv.startsWith("\uFEFF${context.getString(R.string.csv_statistics_header)}"))
        assertEquals(1, statsCsv.count { it == '\uFEFF' })
        assertTrue(statsCsv.startsWith("\uFEFF训练数据统计\n"))
        assertArrayEquals(utf8BomBytes, statsCsv.toByteArray(Charsets.UTF_8).copyOfRange(0, 3))
    }
}

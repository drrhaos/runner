package com.runner.academy.ui.workout

import android.view.View
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.github.mikephil.charting.charts.LineChart
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.runner.academy.R
import com.runner.academy.util.FormatUtils

/**
 * The "HRV · beta" card of the details from a [HrvDisplay]: gone at [HrvDisplay.None]; else the
 * threshold, the RMSSD and the artifacts (in the error colour when the estimates are unreliable),
 * and the α1 chart behind a button, drawn by [drawChart] when first opened.
 */
class HrvCard(
    private val card: View,
    title: TextView,
    private val threshold: TextView,
    private val rmssd: TextView,
    private val quality: TextView,
    private val chartButton: MaterialButton,
    private val chart: LineChart,
    private val drawChart: (LineChart, List<HrvDisplay.Alpha1Point>) -> Unit
) {

    private val context = card.context
    private var shown: HrvDisplay.Value? = null
    private var chartDrawn = false

    init {
        ViewCompat.setAccessibilityHeading(title, true)
        chartButton.setOnClickListener { setChartOpen(chart.visibility != View.VISIBLE) }
    }

    fun show(display: HrvDisplay) {
        if (display !is HrvDisplay.Value) {
            shown = null
            card.visibility = View.GONE
            return
        }
        shown = display
        chartDrawn = false
        threshold.text = display.threshold?.let { t ->
            t.paceMinPerKm?.let { pace ->
                context.getString(R.string.workout_details_hrv_threshold, t.bpm, FormatUtils.formatPace(pace, context))
            } ?: context.getString(R.string.workout_details_hrv_threshold_no_pace, t.bpm)
        } ?: context.getString(R.string.workout_details_hrv_no_threshold)
        threshold.visibility = if (display.alpha1.isEmpty()) View.GONE else View.VISIBLE
        rmssd.text = display.rmssdMs?.let { context.getString(R.string.workout_details_hrv_rmssd, it) }
        rmssd.visibility = if (display.rmssdMs == null) View.GONE else View.VISIBLE
        quality.text = context.getString(
            if (display.reliable) R.string.workout_details_hrv_quality else R.string.workout_details_hrv_unreliable,
            display.artifactPercent
        )
        quality.setTextColor(
            if (display.reliable) {
                MaterialColors.getColor(quality, com.google.android.material.R.attr.colorOnSurfaceVariant)
            } else {
                MaterialColors.getColor(quality, androidx.appcompat.R.attr.colorError)
            }
        )
        // Unreliable estimates are shown greyed, under the line that says why
        val valueColor = MaterialColors.getColor(
            threshold,
            if (display.reliable) com.google.android.material.R.attr.colorOnSurface
            else com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        threshold.setTextColor(valueColor)
        rmssd.setTextColor(valueColor)
        chartButton.visibility = if (display.alpha1.size >= 2) View.VISIBLE else View.GONE
        setChartOpen(false)
        card.visibility = View.VISIBLE
    }

    private fun setChartOpen(open: Boolean) {
        val display = shown
        if (open && display != null && !chartDrawn) {
            drawChart(chart, display.alpha1)
            chartDrawn = true
        }
        chart.visibility = if (open) View.VISIBLE else View.GONE
        chartButton.setText(if (open) R.string.workout_details_hrv_hide_chart else R.string.workout_details_hrv_show_chart)
    }
}

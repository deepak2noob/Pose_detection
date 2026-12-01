package com.example.posebenchmark

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import java.util.Locale
import kotlin.math.max

private data class ChartPoint(val label: String, val value: Double)

/** Small native Canvas chart; drawn only on the results screen. */
private class WorkoutLineChart(activity: ComponentActivity, private val values: List<ChartPoint>,
                               private val suffix: String) : View(activity) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (190 * density).toInt())
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(WorkoutUi.CARD)
        if (values.isEmpty()) return
        val left = 48f * density
        val right = width - 18f * density
        val top = 20f * density
        val bottom = height - 34f * density
        val high = max(0.01, values.maxOf { it.value } * 1.15)
        paint.color = 0xff617182.toInt()
        paint.strokeWidth = density
        canvas.drawLine(left, bottom, right, bottom, paint)
        canvas.drawLine(left, top, left, bottom, paint)
        paint.textSize = 11f * density
        paint.color = Color.LTGRAY
        canvas.drawText(String.format(Locale.US, "%.1f%s", high, suffix), 3f * density, top + 4f * density, paint)
        canvas.drawText("0", 24f * density, bottom + 4f * density, paint)
        val span = right - left
        var previousX = left
        var previousY = bottom
        values.forEachIndexed { index, point ->
            val x = left + if (values.size == 1) span / 2f else span * index / (values.size - 1)
            val y = bottom - ((point.value.coerceAtLeast(0.0) / high) * (bottom - top)).toFloat()
            if (index > 0) {
                paint.color = WorkoutUi.ACCENT
                paint.strokeWidth = 2.5f * density
                canvas.drawLine(previousX, previousY, x, y, paint)
            }
            if (values.size <= 40) {
                paint.color = Color.WHITE
                canvas.drawCircle(x, y, 3f * density, paint)
            }
            if (values.size <= 8 || index == 0 || index == values.lastIndex ||
                (values.size <= 24 && index % 4 == 0)) {
                paint.color = Color.LTGRAY
                paint.textSize = 10f * density
                canvas.drawText(point.label, x - 8f * density, height - 12f * density, paint)
            }
            previousX = x
            previousY = y
        }
    }
}

class WorkoutResultsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = WorkoutResultStore.latest
        val root = WorkoutUi.column(this)
        setContentView(WorkoutUi.screen(this, root))
        if (result == null) {
            root.addView(WorkoutUi.text(this, "No workout results available", 24f))
            root.addView(WorkoutUi.button(this, "Done") { finish() })
            return
        }

        val reps = result.setResults.flatMap { it.repResults }
        val squats = reps.mapNotNull { it.metrics as? SquatRepMetrics }
        val pushUps = reps.mapNotNull { it.metrics as? PushUpRepMetrics }
        val durations = when (result.exercise) {
            ExerciseType.SQUAT -> squats.map { it.durationSeconds }
            ExerciseType.PUSH_UP -> pushUps.map { it.durationSeconds }
            ExerciseType.DEADLIFT, ExerciseType.BENCH_PRESS ->
                reps.mapNotNull { (it.metrics as? LiftRepMetrics)?.durationSeconds }
        }
        val flexions = squats.map { it.maxKneeFlexion }
        val elbowAngles = pushUps.map { it.minimumElbowAngle }
        val summary = buildList {
            add("${result.completedSets}/${result.targetSets} sets completed")
            add("${result.totalReps} reps counted")
            add("Total workout time  ${number(result.durationSeconds)} s")
            if (durations.isNotEmpty()) {
                add("Time spent on counted reps  ${number(durations.sum())} s")
                add("Average rep  ${number(durations.average())} s")
            }
            flexions.filter { it.isFinite() }.takeIf { it.isNotEmpty() }?.let {
                add("Avg. peak knee flexion  ${number(it.average())}°")
            }
            elbowAngles.filter { it.isFinite() }.takeIf { it.isNotEmpty() }?.let {
                add("Avg. lowest elbow angle  ${number(it.average())}°")
            }
        }
        val title = "${result.exercise.label} complete"
        root.addView(WorkoutUi.text(this, title, 30f))
        root.addView(WorkoutUi.text(this, summary.joinToString("\n"), 17f).apply {
            val padding = WorkoutUi.dp(this@WorkoutResultsActivity, 14)
            setPadding(padding, padding, padding, padding)
            background = WorkoutUi.surface(this@WorkoutResultsActivity, WorkoutUi.CARD, 16, WorkoutUi.LINE)
        })

        val technical = result.tracking?.let(::technicalDetails)
        if (technical != null) {
            val details = WorkoutUi.text(this, technical, 14f).apply {
                visibility = View.GONE
                setTextColor(WorkoutUi.MUTED)
            }
            val toggle = WorkoutUi.button(this, "Show tracking details") {}.apply {
                setOnClickListener {
                    val show = details.visibility != View.VISIBLE
                    details.visibility = if (show) View.VISIBLE else View.GONE
                    text = if (show) "Hide tracking details" else "Show tracking details"
                }
            }
            root.addView(toggle)
            root.addView(details)
        }
        root.addView(WorkoutUi.button(this, "Copy session results") {
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(title,
                (listOf(title) + summary + listOfNotNull(technical)).joinToString("\n")))
        })

        if (durations.isNotEmpty()) {
            addRepChart(root, "Rep duration", durations, "s")
            val fastest = durations.indices.minBy { durations[it] }
            val slowest = durations.indices.maxBy { durations[it] }
            root.addView(WorkoutUi.text(this,
                "Fastest rep ${fastest + 1}  ${number(durations[fastest])} s\n" +
                    "Slowest rep ${slowest + 1}  ${number(durations[slowest])} s", 15f))
        }
        if (flexions.isNotEmpty()) addRepChart(root, "Peak knee flexion", flexions, "°")
        if (elbowAngles.isNotEmpty()) addRepChart(root, "Lowest elbow angle", elbowAngles, "°")
        if (result.movementSamples.isNotEmpty()) {
            root.addView(WorkoutUi.text(this, "Squat movement over time", 22f))
            root.addView(WorkoutLineChart(this, result.movementSamples.map {
                ChartPoint(number(it.elapsedSeconds), it.depth)
            }, ""))
            root.addView(WorkoutUi.text(this, "Normalized hip descent", 14f))
        }
        if (result.completedSets > 1) {
            root.addView(WorkoutUi.text(this, "Set breakdown", 22f))
            result.setResults.forEach { set ->
                root.addView(WorkoutUi.text(this,
                    "Set ${set.setNumber}  ${set.completedReps}/${set.targetReps} reps  " +
                        "${number(set.durationSeconds)} s", 16f))
            }
        }
        root.addView(WorkoutUi.button(this, "Done", primary = true) { finish() })
    }

    private fun addRepChart(root: android.widget.LinearLayout, title: String,
                            values: List<Double>, unit: String) {
        val points = values.mapIndexedNotNull { index, value ->
            if (value.isFinite()) ChartPoint((index + 1).toString(), value) else null
        }
        if (points.isEmpty()) return
        root.addView(WorkoutUi.text(this, title, 22f))
        root.addView(WorkoutLineChart(this, points, unit))
    }

    private fun technicalDetails(metrics: WorkoutTrackingMetrics): String = buildString {
        metrics.timeToLockMs?.let { appendLine("Time to first lock  ${number(it / 1000.0)} s") }
        appendLine("Callbacks with required joints  ${metrics.callbacksWithRequiredJoints}/${metrics.callbacks}")
        appendLine("Active-set measurement time  ${number(metrics.measurementMs / 1000.0)} s")
        metrics.meanFps?.let { appendLine("Mean callback FPS  ${number(it)}") }
        metrics.medianFps?.let { appendLine("Median 1-second FPS  ${number(it)}") }
        metrics.minimumIntervalFps?.let { appendLine("Lowest complete 1-second FPS  $it") }
        appendLine("Submit-to-callback latency  ${number(metrics.medianLatencyMs)} ms median / ${metrics.p95LatencyMs} ms P95")
        appendLine("Latency samples  ${metrics.callbacks}")
        metrics.cameras.forEach {
            val lens = if (it.front) "Front" else "Rear"
            appendLine("$lens camera input  ${it.width} x ${it.height}")
        }
        append("Gym Buddy ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        append(" / ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val chipset = android.os.Build.SOC_MODEL
            if (chipset.isNotBlank() && !chipset.equals("unknown", ignoreCase = true)) {
                append(" / $chipset")
            }
        }
    }

    private fun number(value: Double): String = String.format(Locale.US, "%.1f", value)
}

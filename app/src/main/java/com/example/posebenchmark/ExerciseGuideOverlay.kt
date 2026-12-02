package com.example.posebenchmark

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Setup instructions over the preview. They can be reopened without interrupting analysis. */
class ExerciseGuideOverlay(context: Context) : FrameLayout(context) {
    private val title = label(16f, Color.WHITE, bold = true)
    private val camera = label(13f, Color.WHITE)
    private val start = label(13f, Color.WHITE)
    private val coverage = label(13f, Color.WHITE)
    private val framingStatus = label(12f, WorkoutUi.ACCENT)
    private val benchSafety = label(12f, 0xffffd780.toInt()).apply {
        text = BenchPressCoaching.SAFETY
    }
    private val diagram = SetupPoseDiagram(context)
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(4), dp(12), dp(10))
    }
    private val card = ScrollView(context).apply {
        background = WorkoutUi.surface(context, WorkoutUi.CARD, 16, WorkoutUi.LINE)
        addView(body, LayoutParams(-1, -2))
    }
    private val reopen = button("Setup") {
        automatic = false
        setExpanded(true)
    }.apply { contentDescription = "Open exercise setup" }

    val isExpanded: Boolean
        get() = card.visibility == VISIBLE

    private var exercise: ExerciseType? = null
    private var automatic = true
    private var openedAtMs = 0L
    private var visibleSinceMs: Long? = null
    private var pendingStatus = ""
    private var pendingStatusSinceMs = 0L

    init {
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Hide") {
                automatic = false
                setExpanded(false)
            }.apply { contentDescription = "Hide exercise setup" },
                LinearLayout.LayoutParams(-2, dp(48)))
        }
        body.addView(header, LinearLayout.LayoutParams(-1, -2))
        val instructions = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addInstruction("Camera", camera)
            addInstruction("Start", start)
            addInstruction("Keep in view", coverage)
        }
        body.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(diagram, LinearLayout.LayoutParams(dp(84), dp(100)).apply {
                marginEnd = dp(12)
            })
            addView(instructions, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2))
        body.addView(framingStatus, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
        })
        body.addView(benchSafety, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
        })
        addView(card, LayoutParams(-1, -2))
        addView(reopen, LayoutParams(-2, dp(48), Gravity.TOP or Gravity.END))
        setExpanded(false)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = minOf(MeasureSpec.getSize(widthMeasureSpec), dp(480))
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    fun show(profile: ExerciseProfile, display: SetupDisplay) {
        val now = SystemClock.uptimeMillis()
        if (exercise != profile.exercise) {
            exercise = profile.exercise
            val setup = instructionsFor(profile.exercise)
            title.text = "${profile.exercise.label} setup"
            camera.text = setup.camera
            start.text = setup.start
            coverage.text = setup.coverage
            diagram.exercise = profile.exercise
            automatic = true
            openedAtMs = now
            visibleSinceMs = null
            pendingStatus = ""
            framingStatus.text = "Move into the camera frame"
            benchSafety.visibility = if (profile.exercise == ExerciseType.BENCH_PRESS) VISIBLE else GONE
            setExpanded(benchSafety.visibility == VISIBLE)
        }
        if (!isExpanded) return

        val status = when {
            display.coachingLandmarksVisible -> "Key joints are in view"
            display.missingCoachingParts.isNotEmpty() ->
                "Bring your ${display.missingCoachingParts.visiblePartNames()} into view"
            else -> "Move into the camera frame"
        }
        if (status != pendingStatus) {
            pendingStatus = status
            pendingStatusSinceMs = now
        } else if (now - pendingStatusSinceMs >= 350 && framingStatus.text != status) {
            framingStatus.text = status
        }
        if (display.coachingLandmarksVisible) {
            val since = visibleSinceMs ?: now.also { visibleSinceMs = it }
            if (automatic && now - since >= 700 && now - openedAtMs >= 5500) setExpanded(false)
        } else {
            visibleSinceMs = null
        }
    }

    private fun setExpanded(expanded: Boolean) {
        card.visibility = if (expanded) VISIBLE else GONE
        reopen.visibility = if (expanded) GONE else VISIBLE
    }

    private fun LinearLayout.addInstruction(heading: String, details: TextView) {
        addView(label(11f, WorkoutUi.MUTED, bold = true).apply { text = heading })
        addView(details, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
    }

    private fun dp(value: Int) = WorkoutUi.dp(context, value)

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(text: String, action: () -> Unit) = Button(context).apply {
        this.text = text
        textSize = 13f
        isAllCaps = false
        setTextColor(WorkoutUi.ACCENT)
        minWidth = dp(64)
        minHeight = 0
        setPadding(dp(8), 0, dp(8), 0)
        backgroundTintList = null
        background = WorkoutUi.control(context, 0xbb101413.toInt(), 24)
        setOnClickListener { action() }
    }
}

private data class SetupInstructions(val camera: String, val start: String, val coverage: String)

private fun instructionsFor(exercise: ExerciseType) = when (exercise) {
    ExerciseType.SQUAT -> SetupInstructions(
        "Side view at hip height.",
        "Stand tall with feet flat. Pause before bending.",
        "Near shoulder, hip, knee, ankle, heel and toes."
    )
    ExerciseType.PUSH_UP -> SetupInstructions(
        "Low side view with room from head to feet.",
        "Start in a high plank with straight arms and hands under shoulders.",
        "Near shoulder, elbow, wrist, hip and ankle."
    )
    ExerciseType.DEADLIFT -> SetupInstructions(
        "Side view at hip height. Leave space around your back.",
        "Stand tall and still. Wait for the hip-hinge cue.",
        "Nose, near ear, shoulder and hip, plus your back outline."
    )
    ExerciseType.BENCH_PRESS -> SetupInstructions(
        "Raised view from the foot of the bench.",
        "Lie on the bench. Start at the top with both arms extended.",
        "Both shoulders, elbows, wrists and hips."
    )
}

private class SetupPoseDiagram(context: Context) : View(context) {
    private data class Pose(
        val segments: List<List<PointF>>,
        val joints: List<PointF>,
        val head: PointF
    )

    private fun p(x: Int, y: Int) = PointF(x.toFloat(), y.toFloat())
    private val standing = listOf(
        listOf(p(50, 27), p(47, 40), p(45, 64), p(48, 82), p(46, 94), p(43, 101), p(61, 101)),
        listOf(p(47, 40), p(55, 57), p(57, 71))
    )
    private val poses = mapOf(
        ExerciseType.SQUAT to Pose(standing,
            listOf(p(47, 40), p(45, 64), p(48, 82), p(46, 94), p(43, 101), p(61, 101)), p(50, 24)),
        ExerciseType.DEADLIFT to Pose(standing,
            listOf(p(48, 24), p(58, 24), p(47, 40), p(45, 64)), p(50, 24)),
        ExerciseType.PUSH_UP to Pose(
            listOf(listOf(p(27, 53), p(36, 59), p(58, 64), p(73, 69), p(86, 76), p(89, 83)),
                listOf(p(36, 59), p(34, 71), p(32, 84))),
            listOf(p(36, 59), p(34, 71), p(32, 84), p(58, 64), p(86, 76)), p(22, 51)
        ),
        ExerciseType.BENCH_PRESS to Pose(
            listOf(listOf(p(50, 31), p(50, 68)), listOf(p(35, 46), p(65, 46)),
                listOf(p(35, 46), p(28, 32), p(21, 18)), listOf(p(65, 46), p(72, 32), p(79, 18)),
                listOf(p(40, 69), p(60, 69)), listOf(p(40, 69), p(35, 84), p(30, 96)),
                listOf(p(60, 69), p(65, 84), p(70, 96))),
            listOf(p(35, 46), p(65, 46), p(28, 32), p(72, 32), p(21, 18),
                p(79, 18), p(40, 69), p(60, 69)), p(50, 28)
        )
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    var exercise = ExerciseType.SQUAT
        set(value) {
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        background = WorkoutUi.surface(context, WorkoutUi.BG, 12)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pose = poses.getValue(exercise)
        canvas.save()
        canvas.scale(width / 100f, height / 116f)
        paint.color = WorkoutUi.LINE
        paint.strokeWidth = 2f
        paint.style = Paint.Style.STROKE
        canvas.drawRoundRect(8f, 8f, 92f, 108f, 8f, 8f, paint)
        when (exercise) {
            ExerciseType.BENCH_PRESS -> {
                canvas.drawRoundRect(33f, 20f, 67f, 93f, 4f, 4f, paint)
                canvas.drawLine(15f, 18f, 85f, 18f, paint)
            }
            ExerciseType.PUSH_UP -> canvas.drawLine(14f, 85f, 89f, 85f, paint)
            else -> canvas.drawLine(20f, 102f, 80f, 102f, paint)
        }
        paint.color = WorkoutUi.MUTED
        paint.strokeWidth = 3.5f
        for (segment in pose.segments) {
            for (i in 1 until segment.size) {
                val from = segment[i - 1]
                val to = segment[i]
                canvas.drawLine(from.x, from.y, to.x, to.y, paint)
            }
        }
        canvas.drawCircle(pose.head.x, pose.head.y, 7f, paint)
        paint.color = WorkoutUi.ACCENT
        if (exercise == ExerciseType.DEADLIFT) canvas.drawLine(41f, 38f, 39f, 64f, paint)
        paint.style = Paint.Style.FILL
        for (joint in pose.joints) canvas.drawCircle(joint.x, joint.y, 3f, paint)
        canvas.restore()
    }
}

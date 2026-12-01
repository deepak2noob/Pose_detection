package com.example.posebenchmark

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.TextView

/** A brief setup hint that leaves the camera image visible. */
class ExerciseGuideOverlay(context: Context) : TextView(context) {
    init {
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(WorkoutUi.ACCENT)
        val horizontal = WorkoutUi.dp(context, 14)
        val vertical = WorkoutUi.dp(context, 8)
        setPadding(horizontal, vertical, horizontal, vertical)
        background = WorkoutUi.surface(context, WorkoutUi.CARD, 14, WorkoutUi.LINE)
    }

    fun show(profile: ExerciseProfile, display: SetupDisplay) {
        val hint = when (profile.exercise) {
            ExerciseType.SQUAT -> "Stand sideways with your feet in view"
            ExerciseType.PUSH_UP -> "Start in a high plank"
            ExerciseType.DEADLIFT -> "Stand sideways with your head, back and hips in view"
            ExerciseType.BENCH_PRESS -> "Lie on the bench with both arms and hips in view"
        }
        if (text != hint) text = hint
        visibility = if (display.placementLocked) View.GONE else View.VISIBLE
    }
}

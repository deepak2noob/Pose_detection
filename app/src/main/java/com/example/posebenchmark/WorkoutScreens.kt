package com.example.posebenchmark

import android.content.Intent
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

internal object WorkoutUi {
    const val BG = 0xff101413.toInt()
    const val CARD = 0xff1b2420.toInt()
    const val ACCENT = 0xffbded80.toInt()
    const val MUTED = 0xffafbeb5.toInt()
    const val LINE = 0xff38483e.toInt()

    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    fun surface(context: Context, color: Int, radius: Int, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(context, radius).toFloat()
            stroke?.let { setStroke(dp(context, 1), it) }
        }

    fun control(context: Context, color: Int, radius: Int, stroke: Int? = null) =
        RippleDrawable(ColorStateList.valueOf(0x337f9388), surface(context, color, radius, stroke), null)

    fun column(activity: ComponentActivity): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(activity, 24), dp(activity, 24), dp(activity, 24), dp(activity, 24))
        setBackgroundColor(BG)
    }
    fun screen(activity: ComponentActivity, content: LinearLayout) = ScrollView(activity).apply {
        isFillViewport = true
        setBackgroundColor(BG)
        addView(content)
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    fun text(activity: ComponentActivity, value: String, size: Float = 18f): TextView =
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(Color.WHITE)
            setPadding(0, dp(activity, 8), 0, dp(activity, 8))
            if (size >= 24f) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    fun button(activity: ComponentActivity, value: String, primary: Boolean = false, action: () -> Unit): Button =
        Button(activity).apply {
            text = value
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) BG else Color.WHITE)
            backgroundTintList = null
            background = control(activity, if (primary) ACCENT else CARD, 14, if (primary) null else LINE)
            minHeight = dp(activity, 50)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 10) }
            setOnClickListener { action() }
        }
}

class HomeActivity : ComponentActivity() {
    private val occupancyViewModel: GymOccupancyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = WorkoutUi.column(this)
        root.addView(WorkoutUi.text(this, "Gym Buddy", 44f))
        root.addView(WorkoutUi.text(this, "Live form coaching for squats and push-ups", 16f).apply {
            setTextColor(WorkoutUi.MUTED)
        })
        root.addView(WorkoutUi.button(this, "Quick Analyze", primary = true) {
            startActivity(Intent(this, MainActivity::class.java))
        })
        root.addView(WorkoutUi.button(this, "Workout Mode") {
            startActivity(Intent(this, WorkoutSetupActivity::class.java))
        })
        val occupancyPanel = WorkoutUi.column(this).apply {
            val padding = WorkoutUi.dp(this@HomeActivity, 16)
            setPadding(padding, padding, padding, padding)
            background = WorkoutUi.surface(this@HomeActivity, WorkoutUi.CARD, 20, WorkoutUi.LINE)
        }
        root.addView(occupancyPanel, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = WorkoutUi.dp(this@HomeActivity, 28)
        })
        occupancyPanel.addView(WorkoutUi.text(this, "Gym occupancy", 20f))
        val occupancyCard = WorkoutUi.text(this, "Checking gym occupancy…", 15f).apply {
            setTextColor(WorkoutUi.MUTED)
        }
        occupancyPanel.addView(occupancyCard)
        occupancyPanel.addView(WorkoutUi.button(this, "Refresh count") {
            occupancyViewModel.refreshNow()
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                occupancyViewModel.state.collect { state ->
                    occupancyCard.text = when (state) {
                        GymOccupancyUiState.Loading -> "Checking gym occupancy…"
                        GymOccupancyUiState.Unavailable -> "Gym occupancy unavailable"
                        is GymOccupancyUiState.Available -> buildString {
                            val count = state.room.count
                            val personLabel = if (count == 1L) "person" else "people"
                            append("$count $personLabel in the gym")
                            if (state.stale) {
                                append("\nLast updated ${formatAge(state.ageSeconds)} ago")
                                if (state.connectionUnavailable) append("\nConnection temporarily unavailable")
                            } else append("\nUpdated just now")
                            if (state.room.status == "uncertain")
                                append("\nOccupancy estimate may be uncertain")
                            if (state.sessionChanged)
                                append("\nCounter restarted; verify baseline")
                        }
                    }
                }
            }
        }
        setContentView(WorkoutUi.screen(this, root))
    }

    override fun onStart() {
        super.onStart()
        occupancyViewModel.startPolling()
    }

    override fun onStop() {
        occupancyViewModel.stopPolling()
        super.onStop()
    }

    private fun formatAge(seconds: Long): String = when {
        seconds < 60 -> "$seconds sec"
        seconds < 3600 -> "${seconds / 60} min"
        else -> "${seconds / 3600} hr"
    }
}

class WorkoutSetupActivity : ComponentActivity() {
    private var selected: WorkoutExercise? = null
    private var sets = 3
    private var reps = 10

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showRoutine()
    }

    private fun showRoutine() {
        val root = WorkoutUi.column(this)
        root.addView(WorkoutUi.text(this, DefaultRoutines.today.name, 30f))
        root.addView(WorkoutUi.text(this, "Select an exercise"))
        for (exercise in DefaultRoutines.today.exercises) {
            root.addView(WorkoutUi.button(this,
                "${exercise.exerciseType.label}  •  ${exercise.sets} sets × ${exercise.reps} reps") {
                selected = exercise
                sets = exercise.sets
                reps = exercise.reps
                showSetup()
            })
        }
        setContentView(WorkoutUi.screen(this, root))
    }

    private fun showSetup() {
        val exercise = selected ?: return
        val root = WorkoutUi.column(this)
        root.addView(WorkoutUi.text(this, "WORKOUT SETUP", 30f))
        root.addView(WorkoutUi.text(this, "Exercise: ${exercise.exerciseType.label}"))
        val setsLabel = WorkoutUi.text(this, "Sets: $sets", 24f)
        val repsLabel = WorkoutUi.text(this, "Reps per set: $reps", 24f)
        root.addView(setsLabel)
        root.addView(stepper("Sets", { sets }, { sets = it; setsLabel.text = "Sets: $sets" }, 1, 20))
        root.addView(repsLabel)
        root.addView(stepper("Reps", { reps }, { reps = it; repsLabel.text = "Reps per set: $reps" }, 1, 100))
        root.addView(WorkoutUi.button(this, "Start workout", primary = true) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_WORKOUT_EXERCISE, exercise.exerciseType.name)
                putExtra(MainActivity.EXTRA_WORKOUT_SETS, sets)
                putExtra(MainActivity.EXTRA_WORKOUT_REPS, reps)
            })
        })
        root.addView(WorkoutUi.button(this, "Back to exercises") { showRoutine() })
        setContentView(WorkoutUi.screen(this, root))
    }

    private fun stepper(label: String, get: () -> Int, set: (Int) -> Unit,
                        minimum: Int, maximum: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(WorkoutUi.button(this@WorkoutSetupActivity, "− $label") {
            set((get() - 1).coerceAtLeast(minimum))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(WorkoutUi.button(this@WorkoutSetupActivity, "+ $label") {
            set((get() + 1).coerceAtMost(maximum))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selected != null) { selected = null; showRoutine() } else super.onBackPressed()
    }
}

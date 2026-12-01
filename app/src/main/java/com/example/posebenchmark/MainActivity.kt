package com.example.posebenchmark

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout

import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult

import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.nio.ByteBuffer
import java.nio.ByteOrder


class MainActivity : ComponentActivity() {

    // =========================================================
    // EXERCISE MODE
    // =========================================================

    /*
     * Volatile because the selector is changed on the UI thread,
     * while pose results may arrive on another thread.
     */
    @Volatile
    private var selectedExercise =
        ExerciseType.SQUAT


    /*
     * Protect analyzer state while switching exercise modes.
     */
    @Volatile
    private var exerciseSession = 0L

    private val exerciseLock =
        Any()


    // =========================================================
    // UI
    // =========================================================

    private lateinit var previewView: ImageView

    private lateinit var skeletonOverlay: SkeletonOverlay
    private lateinit var guideOverlay: ExerciseGuideOverlay
    private lateinit var cameraStage: FrameLayout
    private val setupController = ExerciseSetupController()
    private val poseTemporalFilter = PoseTemporalFilter()

    private lateinit var statusText: TextView

    private lateinit var exerciseText: TextView
    private lateinit var repCountText: TextView
    private lateinit var exerciseTitleText: TextView
    private lateinit var feedbackCardText: TextView
    private lateinit var poseMetricValues: List<TextView>
    private lateinit var workoutHudContainer: LinearLayout
    private lateinit var workoutHudScroll: ScrollView

    private lateinit var benchSafetyText: TextView
    private val exerciseTabs = mutableMapOf<ExerciseType, Button>()
    private lateinit var nextSetButton: Button
    private var workoutSession: WorkoutSessionManager? = null
    private var workoutResultsOpened = false


    // =========================================================
    // EXERCISE ANALYZERS
    // =========================================================

    private val squatExercise =
        SquatExercise()


    private val pushUpExercise =
        PushUpExercise()
    private val visualCoaching = VisualCoaching()
    private val deadliftCoaching = DeadliftCoaching()
    private val benchPressCoaching = BenchPressCoaching()
    private var lastLiftReps = 0
    private var lastSquatReps = 0
    private var lastPushUpReps = 0
    private var pushUpRepStartMs = -1L
    private var pushUpRepMinElbow = Double.POSITIVE_INFINITY


    private var lastExerciseUiUpdate =
        0L


    // =========================================================
    // CAMERA / MEDIAPIPE
    // =========================================================

    private lateinit var cameraExecutor: ExecutorService

    private var poseLandmarker: PoseLandmarker? = null
    private var outputBackMask: Boolean? = null
    private val pushUpAnalyzer = PushUpAnalyzer()




    // =========================================================
    // FPS COUNTER
    // =========================================================

    private data class SubmittedFrame(val camera: WorkoutCamera, val submitMs: Long,
                                      val padding: CameraFramePadding, val image: Bitmap,
                                      val session: Long)
    private val frameGeometry = LinkedHashMap<Long, SubmittedFrame>()
    @Volatile private var cameraBinding = 0L
    // Accessed by the camera analysis executor.
    private var paddingBinding = -1L
    private var lastPaddingCheckMs = 0L
    private var paddingCandidate = CameraFramePadding()
    private var paddingMatches = 0
    private var confirmedPadding = CameraFramePadding()
    private var lastFrameTimestamp = -1L
    private val uiHandler = Handler(Looper.getMainLooper())
    private var lastPoseUiMs = 0L
    private val poseWatchdog = object : Runnable {
        override fun run() {
            if (::skeletonOverlay.isInitialized && lastPoseUiMs > 0 &&
                SystemClock.elapsedRealtime() - lastPoseUiMs > 800) {
                lastPoseUiMs = 0
                val setup = synchronized(exerciseLock) {
                    resetCoaching()
                    poseTemporalFilter.reset()
                    squatExercise.onPoseLost(SystemClock.uptimeMillis())
                    pushUpExercise.onPoseLost()
                    pushUpRepStartMs = -1L
                    pushUpRepMinElbow = Double.POSITIVE_INFINITY
                    setupController.onTrackingLost()
                }
                skeletonOverlay.clear()
                guideOverlay.show(currentProfile(), setup)
                updatePoseMetrics(null, null, null)
                showTrackingPrompt("Waiting for camera frames")
            }
            uiHandler.postDelayed(this, 300)
        }
    }

    private var poseFrameCount =
        0
    private var poseFps: Float? = null

    private var fpsWindowStart =
        0L


    companion object {
        const val EXTRA_WORKOUT_EXERCISE = "workout_exercise"
        const val EXTRA_WORKOUT_SETS = "workout_sets"
        const val EXTRA_WORKOUT_REPS = "workout_reps"

        private const val TAG =
            "PoseBenchmark"


        private const val MODEL_NAME =
            "pose_landmarker_full.task"
    }


    // =========================================================
    // CAMERA PERMISSION
    // =========================================================

    private val cameraPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->

            if (granted) {

                startCamera()

            } else {

                Toast.makeText(
                    this,
                    "Camera permission is required",
                    Toast.LENGTH_LONG
                ).show()
            }
        }


    // =========================================================
    // ON CREATE
    // =========================================================

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {

        super.onCreate(
            savedInstanceState
        )

        val requestedExercise = intent.getStringExtra(EXTRA_WORKOUT_EXERCISE)
        ExerciseType.entries.firstOrNull { it.name == requestedExercise }?.let { exercise ->
            val sets = intent.getIntExtra(EXTRA_WORKOUT_SETS, 3).coerceIn(1, 20)
            val reps = intent.getIntExtra(EXTRA_WORKOUT_REPS, 10).coerceIn(1, 100)
            selectedExercise = exercise
            workoutSession = WorkoutSessionManager(WorkoutExercise(exercise, sets, reps))
            workoutSession!!.start(SystemClock.uptimeMillis())
        }


        // =====================================================
        // ROOT
        // =====================================================

        val root =
            FrameLayout(this).apply { setBackgroundColor(WorkoutUi.BG) }
        cameraStage = FrameLayout(this)
        root.addView(cameraStage, FrameLayout.LayoutParams(-1, -1))

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }


        // =====================================================
        // CAMERA PREVIEW
        // =====================================================

        previewView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }


        cameraStage.addView(
            previewView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )


        // =====================================================
        // SKELETON OVERLAY
        // =====================================================

        skeletonOverlay =
            SkeletonOverlay(this)


        cameraStage.addView(
            skeletonOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        guideOverlay = ExerciseGuideOverlay(this)
        cameraStage.addView(guideOverlay, FrameLayout.LayoutParams(-1, -2,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(uiDp(10), uiDp(12), uiDp(10), 0) })
        guideOverlay.show(currentProfile(),
            SetupDisplay())


        // =====================================================
        // FPS / MEDIAPIPE STATUS
        // =====================================================

        statusText =
            TextView(this).apply {

                text =
                    "MediaPipe Full\nLoading model..."


                setTextColor(
                    Color.WHITE
                )


                textSize =
                    16f


                setBackgroundColor(
                    Color.argb(
                        150,
                        0,
                        0,
                        0
                    )
                )


                setPadding(
                    24,
                    16,
                    24,
                    16
                )
            }


        val statusParams =
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {

                gravity =
                    Gravity.TOP or
                            Gravity.START


                leftMargin =
                    20


                topMargin =
                    20
            }


        root.addView(
            statusText,
            statusParams
        )
        statusText.visibility = View.GONE


        // =====================================================
        // EXERCISE SELECTOR
        // =====================================================

        val toolbar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(uiDp(4), uiDp(4), uiDp(4), uiDp(4))
            background = WorkoutUi.surface(this@MainActivity, WorkoutUi.CARD, 20, WorkoutUi.LINE)
        }
        val back = WorkoutUi.button(this, "\u2190") { finish() }.apply {
            contentDescription = "Back"
            textSize = 24f
            setPadding(0, 0, 0, 0)
            background = WorkoutUi.control(this@MainActivity, WorkoutUi.CARD, 14)
        }
        toolbar.addView(back, LinearLayout.LayoutParams(uiDp(48), uiDp(48)))
        val center = LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = uiDp(4)
            marginEnd = uiDp(4)
        }
        if (workoutSession == null) {
            val selector = LinearLayout(this).apply {
                setPadding(uiDp(3), uiDp(3), uiDp(3), uiDp(3))
                background = WorkoutUi.surface(this@MainActivity, WorkoutUi.BG, 15)
            }
            ExerciseType.entries.forEach { exercise ->
                val tab = exerciseTab(exercise)
                exerciseTabs[exercise] = tab
                selector.addView(tab, LinearLayout.LayoutParams(0, uiDp(48), 1f))
            }
            toolbar.addView(selector, center)
        } else {
            toolbar.addView(cameraLabel(16f, Color.WHITE).apply { text = "Workout" }, center)
        }
        toolbar.addView(ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_camera)
            contentDescription = "Switch front/back camera"
            setColorFilter(Color.WHITE)
            background = WorkoutUi.control(this@MainActivity, WorkoutUi.CARD, 14)
            setOnClickListener { switchCamera() }
        }, LinearLayout.LayoutParams(uiDp(48), uiDp(48)))
        root.addView(toolbar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(uiDp(14), uiDp(8), uiDp(14), 0)
        })

        exerciseText = TextView(this).apply { visibility = View.GONE }
        root.addView(exerciseText)
        workoutHudContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = WorkoutUi.surface(this@MainActivity, WorkoutUi.CARD, 22, WorkoutUi.LINE)
            setPadding(uiDp(14), uiDp(12), uiDp(14), uiDp(12))
        }
        val summary = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        exerciseTitleText = cameraLabel(16f, WorkoutUi.ACCENT).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            text = selectedExercise.label
        }
        summary.addView(exerciseTitleText, LinearLayout.LayoutParams(0, -2, 1f))
        repCountText = cameraLabel(32f, Color.WHITE).apply { text = "0" }
        summary.addView(repCountText)
        summary.addView(cameraLabel(12f, WorkoutUi.MUTED).apply {
            text = "REPS"
            setPadding(uiDp(6), 0, 0, 0)
        })
        workoutHudContainer.addView(summary)

        feedbackCardText = cameraLabel(14f, Color.WHITE).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = uiDp(40)
            setPadding(uiDp(12), uiDp(6), uiDp(12), uiDp(6))
        }
        workoutHudContainer.addView(feedbackCardText, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = uiDp(8)
        })
        showTrackingPrompt("Looking for you...")
        benchSafetyText = cameraLabel(12f, WorkoutUi.MUTED).apply {
            text = BenchPressCoaching.SAFETY
            gravity = Gravity.START
            setPadding(uiDp(4), uiDp(6), uiDp(4), 0)
            visibility = if (selectedExercise == ExerciseType.BENCH_PRESS) View.VISIBLE else View.GONE
        }
        workoutHudContainer.addView(benchSafetyText, LinearLayout.LayoutParams(-1, -2))

        val metrics = LinearLayout(this).apply {
            background = WorkoutUi.surface(this@MainActivity, WorkoutUi.BG, 12)
            setPadding(0, uiDp(8), 0, uiDp(8))
        }
        poseMetricValues = listOf("POSE FPS", "LATENCY", "FORM").map { label ->
            val value = cameraLabel(16f, Color.WHITE)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(value, LinearLayout.LayoutParams(-1, -2))
                addView(cameraLabel(10f, WorkoutUi.MUTED).apply {
                    text = label
                    letterSpacing = .07f
                }, LinearLayout.LayoutParams(-1, -2))
            }
            metrics.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            value
        }
        workoutHudContainer.addView(metrics, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = uiDp(8)
        })
        updatePoseMetrics(null, null, null)
        workoutHudScroll = ScrollView(this).apply {
            addView(workoutHudContainer, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(workoutHudScroll, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(uiDp(14), 0, uiDp(14), uiDp(12))
        })
        nextSetButton = Button(this).apply {
            text = "Start next set"
            setTextColor(WorkoutUi.BG)
            backgroundTintList = null
            background = WorkoutUi.control(this@MainActivity, WorkoutUi.ACCENT, 12)
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener {
                synchronized(exerciseLock) {
                    if (workoutSession?.state == WorkoutSessionState.SET_COMPLETE) {
                        squatExercise.resetSession()
                        pushUpExercise.resetSession()
                        resetCoaching()
                        pushUpRepStartMs = -1L
                        pushUpRepMinElbow = Double.POSITIVE_INFINITY
                        workoutSession!!.startNextSet(SystemClock.uptimeMillis())
                    }
                }
                visibility = View.GONE
            }
        }
        workoutHudContainer.addView(nextSetButton, LinearLayout.LayoutParams(-1, -2))

        val fitPortraitPreview = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                val params = cameraStage.layoutParams as FrameLayout.LayoutParams
                val top = toolbar.bottom - root.paddingTop + uiDp(4)
                val bottom = root.height - root.paddingBottom - workoutHudScroll.top + uiDp(4)
                if (toolbar.height > 0 && workoutHudContainer.height > 0 &&
                    (params.topMargin != top || params.bottomMargin != bottom)) {
                    params.topMargin = top
                    params.bottomMargin = bottom
                    cameraStage.layoutParams = params
                }
            }
        }
        toolbar.addOnLayoutChangeListener(fitPortraitPreview)
        workoutHudScroll.addOnLayoutChangeListener(fitPortraitPreview)

        setContentView(
            root
        )
        updateCameraLayout(resources.configuration)
        updateExerciseOrientation()


        /* Show the selected exercise's guide before the first camera result. */
        skeletonOverlay.setGuidance(PostureGuidance())
        guideOverlay.show(currentProfile(),
            SetupDisplay())
        updateSelectorUi()


        // =====================================================
        // BACKGROUND THREAD
        // =====================================================

        cameraExecutor =
            Executors.newSingleThreadExecutor()


        cameraExecutor.execute {

            setupPoseLandmarker(selectedExercise == ExerciseType.DEADLIFT)
        }


        // =====================================================
        // CAMERA PERMISSION
        // =====================================================

        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) ==
            PackageManager.PERMISSION_GRANTED
        ) {

            startCamera()

        } else {

            cameraPermissionLauncher.launch(
                Manifest.permission.CAMERA
            )
        }
    }


    // =========================================================
    // EXERCISE SELECTOR
    // =========================================================

    private fun selectExercise(
        newExercise: ExerciseType
    ) {

        if (
            selectedExercise ==
            newExercise
        ) {

            return
        }


        synchronized(
            exerciseLock
        ) {

            /*
             * Switching exercises starts a clean session.
             *
             * This prevents an unfinished squat/push-up state
             * from being carried into another exercise.
             */
            exerciseSession++
            squatExercise.resetSession()

            pushUpExercise.resetSession()
            lastSquatReps = 0
            lastPushUpReps = 0
            lastLiftReps = 0
            pushUpRepStartMs = -1L
            pushUpRepMinElbow = Double.POSITIVE_INFINITY

            setupController.reset()
            resetCoaching()
            poseTemporalFilter.reset()


            selectedExercise =
                newExercise
        }


        lastExerciseUiUpdate =
            0L


        skeletonOverlay.setGuidance(PostureGuidance())
        skeletonOverlay.clear()
        guideOverlay.show(currentProfile(),
            SetupDisplay())
        updatePoseMetrics(null, null, null)
        benchSafetyText.visibility = if (newExercise == ExerciseType.BENCH_PRESS) View.VISIBLE else View.GONE
        showTrackingPrompt("Looking for you...")
        updateSelectorUi()
        updateExerciseOrientation()


        exerciseText.setTextColor(
            Color.WHITE
        )

        val exName = newExercise.label
        exerciseText.text = "$exName   0 reps"
        if (::exerciseTitleText.isInitialized) {
            exerciseTitleText.text = exName
            repCountText.text = "0"
        }


        Log.d(
            TAG,
            "Exercise selected: $newExercise"
        )
    }

    private fun currentProfile(): ExerciseProfile = ExerciseProfile.forExercise(selectedExercise)

    private fun resetCoaching() {
        visualCoaching.reset()
        deadliftCoaching.reset()
        benchPressCoaching.reset()
    }

    private fun updateExerciseOrientation() {
        val orientation = if (selectedExercise == ExerciseType.PUSH_UP || selectedExercise == ExerciseType.BENCH_PRESS)
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    private fun updateCameraLayout(configuration: Configuration) {
        val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val hudWidth = if (landscape) uiDp(216) else ViewGroup.LayoutParams.MATCH_PARENT
        workoutHudScroll.layoutParams = FrameLayout.LayoutParams(hudWidth, -2,
            if (landscape) Gravity.END or Gravity.TOP else Gravity.BOTTOM).apply {
            setMargins(uiDp(14), if (landscape) uiDp(72) else 0, uiDp(14), uiDp(12))
        }
        cameraStage.layoutParams = FrameLayout.LayoutParams(-1, -1).apply {
            topMargin = uiDp(70)
            if (landscape) {
                rightMargin = uiDp(244)
            } else {
                bottomMargin = workoutHudScroll.height + uiDp(16)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::cameraStage.isInitialized) return
        cameraBinding++
        updateCameraLayout(newConfig)
        synchronized(exerciseLock) {
            exerciseSession++
            poseTemporalFilter.reset()
            resetCoaching()
            squatExercise.onPoseLost(SystemClock.uptimeMillis())
            pushUpExercise.onPoseLost()
        }
        synchronized(frameGeometry) { frameGeometry.clear() }
        skeletonOverlay.clear()
        lastPoseUiMs = 0
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ::cameraExecutor.isInitialized) {
            previewView.doOnLayout { startCamera() }
        }
    }

    private fun uiDp(value: Int) = WorkoutUi.dp(this, value)

    private fun cameraLabel(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    private fun exerciseTab(exercise: ExerciseType) = Button(this).apply {
        text = exercise.label
        isAllCaps = false
        textSize = 14f
        minimumWidth = 0
        minimumHeight = 0
        setPadding(0, 0, 0, 0)
        backgroundTintList = null
        setOnClickListener { selectExercise(exercise) }
    }

    private fun updateSelectorUi() {
        exerciseTabs.forEach { (exercise, tab) ->
            val selected = exercise == selectedExercise
            tab.isSelected = selected
            tab.setTextColor(if (selected) WorkoutUi.BG else WorkoutUi.MUTED)
            tab.background = WorkoutUi.control(this, if (selected) WorkoutUi.ACCENT else WorkoutUi.BG, 11)
        }
    }


    // =========================================================
    // MEDIAPIPE SETUP
    // =========================================================

    // Camera analysis runs on a single executor. Only deadlift needs a person mask.
    private fun setupPoseLandmarker(backMask: Boolean) {
        outputBackMask = backMask
        poseLandmarker?.close()
        poseLandmarker = null

        try {

            val baseOptions =
                BaseOptions.builder()

                    .setDelegate(
                        Delegate.CPU
                    )

                    .setModelAssetPath(
                        MODEL_NAME
                    )

                    .build()


            val options =
                PoseLandmarker
                    .PoseLandmarkerOptions
                    .builder()

                    .setBaseOptions(
                        baseOptions
                    )

                    /*
                     * ONE PERSON ONLY.
                     */
                    .setNumPoses(
                        1
                    )

                    .setMinPoseDetectionConfidence(
                        0.5f
                    )

                    .setMinPosePresenceConfidence(
                        0.5f
                    )

                    .setMinTrackingConfidence(
                        0.5f
                    )

                    .setRunningMode(
                        RunningMode.LIVE_STREAM
                    )
                    .setOutputSegmentationMasks(backMask)

                    .setResultListener { result, _ ->

                        try {
                            onPoseResult(result)
                        } finally {
                            result.segmentationMasks().orElse(emptyList()).forEach { it.close() }
                        }
                    }

                    .setErrorListener { error ->

                        Log.e(
                            TAG,
                            "MediaPipe error",
                            error
                        )
                    }

                    .build()


            poseLandmarker =
                PoseLandmarker.createFromOptions(
                    this,
                    options
                )


            fpsWindowStart =
                SystemClock.elapsedRealtime()


            runOnUiThread {

                statusText.text =
                    "MediaPipe Full\nWaiting for pose..."
            }


            Log.d(
                TAG,
                "MediaPipe Pose Landmarker loaded"
            )


        } catch (e: Exception) {

            Log.e(
                TAG,
                "Could not load Pose Landmarker",
                e
            )


            runOnUiThread {

                statusText.text =
                    "MediaPipe model failed to load"
                statusText.visibility = View.VISIBLE
            }
        }
    }


    // =========================================================
    // CAMERAX
    // =========================================================

    private var isFrontCamera = false
    private fun switchCamera() {
        isFrontCamera = !isFrontCamera
        if (::skeletonOverlay.isInitialized) {
            skeletonOverlay.isMirrored = isFrontCamera
            skeletonOverlay.clear()
        }
        synchronized(exerciseLock) {
            exerciseSession++
            setupController.reset()
            resetCoaching()
            poseTemporalFilter.reset()
            squatExercise.onPoseLost(SystemClock.uptimeMillis())
            pushUpExercise.onPoseLost()
            pushUpRepStartMs = -1L
            pushUpRepMinElbow = Double.POSITIVE_INFINITY
        }
        synchronized(frameGeometry) { frameGeometry.clear() }
        lastPoseUiMs = 0
        guideOverlay.reset(currentProfile())
        updatePoseMetrics(null, null, null)
        showTrackingPrompt("Looking for you...")
        startCamera()
    }
    private fun startCamera() {
        val binding = ++cameraBinding
        synchronized(frameGeometry) { frameGeometry.clear() }
        previewView.setImageDrawable(null)
        setPreviewFraming(1f, 0f, 0f)

        val cameraProviderFuture =
            ProcessCameraProvider.getInstance(
                this
            )


        cameraProviderFuture.addListener({

            try {

                val cameraProvider =
                    cameraProviderFuture.get()
                if (binding != cameraBinding || isFinishing || isDestroyed) return@addListener
                if (previewView.width <= 0 || previewView.height <= 0) {
                    if (!previewView.isLaidOut) previewView.doOnLayout { startCamera() }
                    return@addListener
                }
                val targetRotation = previewView.display?.rotation ?: Surface.ROTATION_0
                val viewPort = ViewPort.Builder(
                    Rational(previewView.width, previewView.height), targetRotation
                ).setScaleType(ViewPort.FILL_CENTER).build()


                // -------------------------------------------------
                // Image Analysis
                // -------------------------------------------------

                val imageAnalysis =
                    ImageAnalysis.Builder()
                        .setTargetRotation(targetRotation)

                        .setBackpressureStrategy(
                            ImageAnalysis
                                .STRATEGY_KEEP_ONLY_LATEST
                        )

                        .setOutputImageFormat(
                            ImageAnalysis
                                .OUTPUT_IMAGE_FORMAT_RGBA_8888
                        )

                        .build()


                imageAnalysis.setAnalyzer(
                    cameraExecutor
                ) { imageProxy ->

                    analyzeFrame(
                        imageProxy, binding
                    )
                }


                // -------------------------------------------------
                // Bind camera
                // -------------------------------------------------

                cameraProvider.unbindAll()


                val useCases = UseCaseGroup.Builder()
                    .setViewPort(viewPort)
                    .addUseCase(imageAnalysis)
                    .build()
                val cameraSelector = CameraSelector.Builder()
    .requireLensFacing(
        if (isFrontCamera) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
    )
    .build()

if (::skeletonOverlay.isInitialized) {
    skeletonOverlay.isMirrored = isFrontCamera
}

cameraProvider.bindToLifecycle(
    this,
    cameraSelector,
    useCases
)


            } catch (e: Exception) {

                Log.e(
                    TAG,
                    "Camera failed",
                    e
                )


                Toast.makeText(
                    this,
                    "Unable to start camera",
                    Toast.LENGTH_LONG
                ).show()
                statusText.text = "Unable to start camera"
                statusText.visibility = View.VISIBLE
            }


        }, ContextCompat.getMainExecutor(this))
    }


    // =========================================================
    // CAMERA FRAME -> MEDIAPIPE
    // =========================================================

    private fun analyzeFrame(
        imageProxy: ImageProxy,
        binding: Long
    ) {

        val frameStartMs = SystemClock.uptimeMillis()
        val session = exerciseSession
        val backMask = selectedExercise == ExerciseType.DEADLIFT
        if (binding == cameraBinding && outputBackMask != backMask) setupPoseLandmarker(backMask)
        val landmarker =
            poseLandmarker


        if (
            landmarker ==
            null || binding != cameraBinding
        ) {

            imageProxy.close()

            return
        }


        val rotationDegrees =
            imageProxy
                .imageInfo
                .rotationDegrees


        // -------------------------------------------------
        // RGBA camera frame -> bitmap
        // -------------------------------------------------

        val cropRect = android.graphics.Rect(imageProxy.cropRect)
        val bitmapBuffer =
            Bitmap.createBitmap(
                imageProxy.width,
                imageProxy.height,
                Bitmap.Config.ARGB_8888
            )


        try {

            val plane = imageProxy.planes[0]
            val source = plane.buffer.duplicate()
            val packed = ByteBuffer.allocate(imageProxy.width * imageProxy.height * 4)
            val row = ByteArray(imageProxy.width * 4)
            for (y in 0 until imageProxy.height) {
                if (plane.pixelStride == 4) {
                    source.position(y * plane.rowStride)
                    source.get(row, 0, row.size)
                } else {
                    for (x in 0 until imageProxy.width) {
                        val pixel = y * plane.rowStride + x * plane.pixelStride
                        for (channel in 0..3) row[x * 4 + channel] = source.get(pixel + channel)
                    }
                }
                packed.put(row)
            }
            packed.rewind()
            bitmapBuffer.copyPixelsFromBuffer(packed)


        } catch (e: Exception) {

            Log.e(
                TAG,
                "Frame conversion failed",
                e
            )


            return


        } finally {

            imageProxy.close()
        }


        // -------------------------------------------------
        // Rotate frame
        // -------------------------------------------------

        val matrix =
            Matrix().apply {

                postRotate(
                    rotationDegrees.toFloat()
                )
            }


        val croppedBitmap = Bitmap.createBitmap(bitmapBuffer, cropRect.left, cropRect.top,
            cropRect.width(), cropRect.height())
        val rotatedBitmap =
            Bitmap.createBitmap(
                croppedBitmap,
                0,
                0,
                croppedBitmap.width,
                croppedBitmap.height,
                matrix,
                true
            )
        val padding = checkCameraPadding(rotatedBitmap, binding, frameStartMs)


        // -------------------------------------------------
        // Bitmap -> MediaPipe image
        // -------------------------------------------------

        val mpImage =
            BitmapImageBuilder(
                rotatedBitmap
            ).build()


        // -------------------------------------------------
        // Async inference
        // -------------------------------------------------

        val frameTime = synchronized(frameGeometry) {
            if (binding != cameraBinding || session != exerciseSession) return
            val timestamp = maxOf(frameStartMs, lastFrameTimestamp + 1)
            lastFrameTimestamp = timestamp
            frameGeometry[timestamp] = SubmittedFrame(
                WorkoutCamera(isFrontCamera, rotatedBitmap.width, rotatedBitmap.height),
                SystemClock.uptimeMillis(), padding, rotatedBitmap, session
            )
            while (frameGeometry.size > 12) frameGeometry.remove(frameGeometry.keys.first())
            timestamp
        }
        try {

            landmarker.detectAsync(
                mpImage,
                frameTime
            )


        } catch (e: Exception) {

            synchronized(frameGeometry) { frameGeometry.remove(frameTime) }

            Log.e(
                TAG,
                "Pose detection failed",
                e
            )
        }
    }

    private fun checkCameraPadding(bitmap: Bitmap, binding: Long, now: Long): CameraFramePadding {
        if (paddingBinding != binding) {
            paddingBinding = binding
            lastPaddingCheckMs = 0L
            paddingCandidate = CameraFramePadding()
            paddingMatches = 0
            confirmedPadding = CameraFramePadding()
        }
        if (now - lastPaddingCheckMs >= 220) {
            lastPaddingCheckMs = now
            val sample = CameraFramePadding.detect(bitmap.width, bitmap.height, bitmap::getPixel)
            paddingMatches = if (sample == paddingCandidate) paddingMatches + 1 else 1
            paddingCandidate = sample
            if (paddingMatches >= 3 && confirmedPadding != sample) {
                confirmedPadding = sample
                Log.d(TAG, "Camera feed padding: $sample")
            }
        }
        return confirmedPadding
    }

    private fun updatePreviewFraming(frame: SubmittedFrame) {
        if (previewView.width <= 0 || previewView.height <= 0) return
        val camera = frame.camera
        previewView.setImageBitmap(frame.image)
        val padding = frame.padding
        val scaleX = previewView.width.toFloat() / camera.width
        val scaleY = previewView.height.toFloat() / camera.height
        val scale = maxOf(scaleX, scaleY)
        val cropScale = maxOf(scaleX / (1f - padding.left - padding.right),
            scaleY / (1f - padding.top - padding.bottom))
        val zoom = (cropScale / scale).coerceIn(1f, 1.5f)
        val shiftX = (padding.right - padding.left) * camera.width * scale * zoom / 2
        val shiftY = (padding.bottom - padding.top) * camera.height * scale * zoom / 2
        setPreviewFraming(zoom, if (camera.front) -shiftX else shiftX, shiftY, camera.front)
    }

    private fun setPreviewFraming(zoom: Float, shiftX: Float, shiftY: Float, front: Boolean = false) {
        val previewScaleX = if (front) -zoom else zoom
        if (previewView.scaleX == previewScaleX && previewView.translationX == shiftX &&
            previewView.translationY == shiftY) return
        for (view in listOf(previewView, skeletonOverlay)) {
            view.scaleX = if (view === previewView) previewScaleX else zoom
            view.scaleY = zoom
            view.translationX = shiftX
            view.translationY = shiftY
        }
    }


    // =========================================================
    // MEDIAPIPE RESULT
    // =========================================================

    private fun onPoseResult(
        result: PoseLandmarkerResult
    ) {

        val callbackMs = SystemClock.uptimeMillis()
        val frame = synchronized(frameGeometry) {
            frameGeometry.remove(result.timestampMs())
        } ?: return
        if (frame.session != exerciseSession) return

        poseFrameCount++


        val currentTime =
            SystemClock.elapsedRealtime()


        val elapsed =
            currentTime -
                    fpsWindowStart
        if (elapsed >= 1000) {
            poseFps = poseFrameCount * 1000f / elapsed
        }


        val rawLandmarks = result.landmarks().firstOrNull()
        val filteredPose = rawLandmarks?.let { raw ->
            synchronized(exerciseLock) {
                if (frame.session != exerciseSession) return
                poseTemporalFilter.process(PoseObservation.fromMediaPipe(
                    result.timestampMs(), frame.camera.width, frame.camera.height, raw))
            }
        }
        val filteredLandmarks = filteredPose?.toMediaPipe()
        val poseDetected = filteredLandmarks != null


        /*
         * Only ONE of these will contain a result per frame.
         */
        var squatResult: SquatExerciseResult? =
            null


        var pushUpResult: PushUpExerciseResult? =
            null

        var liftResult: LiftFrame? = null

        /*
         * Remember which exercise was used for this specific
         * pose result.
         */
        val activeExercise: ExerciseType
        val activeSession: Long
        var activeGuidance = PostureGuidance()
        var activeSetup = SetupDisplay()

        // =====================================================
        // SKELETON
        // =====================================================

        if (poseDetected) {
            val landmarks = filteredLandmarks!!
            val frameWidth = frame.camera.width
            val frameHeight = frame.camera.height
            val guidance: PostureGuidance
            val setup: SetupDisplay
            val profile: ExerciseProfile

            synchronized(exerciseLock) {
                if (frame.session != exerciseSession) return
                activeExercise = selectedExercise
                activeSession = exerciseSession
                profile = currentProfile()
                setup = setupController.update(profile, rawLandmarks, result.timestampMs())
                workoutSession?.recordTracking(callbackMs, frame.submitMs, setup, frame.camera)
                activeSetup = setup
                guidance = if (!setup.canScore) {
                    squatExercise.onPoseLost(result.timestampMs())
                    pushUpExercise.onPoseLost()
                    pushUpRepStartMs = -1L
                    pushUpRepMinElbow = Double.POSITIVE_INFINITY
                    resetCoaching()
                    PostureGuidance()
                } else when (activeExercise) {
                    ExerciseType.SQUAT -> {
                        squatResult = squatExercise.analyze(
                            landmarks, frameWidth, frameHeight, result.timestampMs()
                        )
                        lastSquatReps = squatResult!!.repCount
                        workoutSession?.let { session ->
                            val measurement = squatResult!!
                            session.recordSample(result.timestampMs(),
                                (measurement.standingBaseline ?: measurement.smoothedHipSignal) -
                                    measurement.smoothedHipSignal)
                            measurement.completedRep?.let {
                                session.completedRep(result.timestampMs(), it)
                            }
                        }
                        visualCoaching.squat(landmarks, frameWidth, frameHeight,
                            squatResult!!, result.timestampMs())
                    }
                    ExerciseType.PUSH_UP -> {
                        pushUpResult = pushUpExercise.analyze(landmarks, frameWidth, frameHeight)
                        val measurement = pushUpResult!!
                        if (measurement.phase == PushUpPhase.DESCENDING &&
                            pushUpRepStartMs < 0) pushUpRepStartMs = result.timestampMs()
                        if (pushUpRepStartMs >= 0 && measurement.averageElbowAngle.isFinite())
                            pushUpRepMinElbow = minOf(pushUpRepMinElbow,
                                measurement.averageElbowAngle)
                        if (measurement.repCount > lastPushUpReps) {
                            workoutSession?.let { session ->
                                session.completedRep(result.timestampMs(), PushUpRepMetrics(
                                    if (pushUpRepStartMs >= 0) pushUpRepStartMs else result.timestampMs(),
                                    result.timestampMs(),
                                    pushUpRepMinElbow.takeIf { it.isFinite() }
                                        ?: measurement.averageElbowAngle))
                            }
                            pushUpRepStartMs = -1L
                            pushUpRepMinElbow = Double.POSITIVE_INFINITY
                        }
                        lastPushUpReps = pushUpResult!!.repCount
                        visualCoaching.pushUp(landmarks,
                            pushUpAnalyzer.analyze(landmarks, frameWidth, frameHeight),
                            pushUpResult!!, result.timestampMs())
                    }
                    ExerciseType.DEADLIFT, ExerciseType.BENCH_PRESS -> {
                        val lift = if (activeExercise == ExerciseType.DEADLIFT) {
                            deadliftCoaching.analyze(landmarks, frameWidth, frameHeight,
                                result.timestampMs(), personMask(result))
                        } else {
                            benchPressCoaching.analyze(landmarks,
                                result.worldLandmarks().firstOrNull().orEmpty(), result.timestampMs())
                        }
                        liftResult = lift
                        lift.completedRep?.let {
                            lastLiftReps++
                            workoutSession?.completedRep(result.timestampMs(), it)
                        }
                        lift.guidance
                    }
                }
                activeGuidance = guidance
            }

            runOnUiThread {
                // Reject queued results from a previous session, including A -> B -> A switches.
                if (exerciseSession == activeSession) {
                    lastPoseUiMs = SystemClock.elapsedRealtime()
                    updatePreviewFraming(frame)
                    skeletonOverlay.setLandmarks(rawLandmarks.orEmpty(), frameWidth, frameHeight)
                    // NOT_READY supplies empty guidance without hiding partial landmarks.
                    skeletonOverlay.setGuidance(guidance)
                    guideOverlay.show(profile, setup)
                }
            }
        } else {
            val setup: SetupDisplay
            val profile: ExerciseProfile
            synchronized(exerciseLock) {
                if (frame.session != exerciseSession) return
                activeExercise = selectedExercise
                activeSession = exerciseSession
                profile = currentProfile()
                setup = setupController.update(profile, null, result.timestampMs())
                workoutSession?.recordTracking(callbackMs, frame.submitMs, setup, frame.camera)
                activeSetup = setup
                activeGuidance = PostureGuidance()
                resetCoaching()
                pushUpRepStartMs = -1L
                pushUpRepMinElbow = Double.POSITIVE_INFINITY
                when (activeExercise) {
                    ExerciseType.SQUAT -> squatExercise.onPoseLost(result.timestampMs())
                    ExerciseType.PUSH_UP -> pushUpExercise.onPoseLost()
                    ExerciseType.DEADLIFT, ExerciseType.BENCH_PRESS -> Unit
                }
            }
            runOnUiThread {
                if (exerciseSession == activeSession) {
                    lastPoseUiMs = SystemClock.elapsedRealtime()
                    updatePreviewFraming(frame)
                    skeletonOverlay.clear()
                    guideOverlay.show(profile, setup)
                }
            }
        }

        // =====================================================
        // EXERCISE UI (High-contrast, Large HUD)
        // =====================================================

        if (
            currentTime -
            lastExerciseUiUpdate >=
            100
        ) {

            lastExerciseUiUpdate =
                currentTime

            val currentSquatRes = squatResult
            val currentLiftRes = liftResult
            val currentGuidance = activeGuidance
            val currentSetup = activeSetup
            val currentExercise = activeExercise
            val currentFps = poseFps

            val quickReps = when (activeExercise) {
                ExerciseType.SQUAT -> lastSquatReps
                ExerciseType.PUSH_UP -> lastPushUpReps
                ExerciseType.DEADLIFT, ExerciseType.BENCH_PRESS -> lastLiftReps
            }
            val compactDisplay = "${activeExercise.label.uppercase()}   $quickReps reps"
            runOnUiThread {
                if (
                    exerciseSession == activeSession
                ) {
                    val session = workoutSession
                    val repsToShow = if (session != null) {
                        session.currentRep
                    } else {
                        quickReps
                    }
                    val exName = currentExercise.label

                    if (::repCountText.isInitialized) {
                        updatePoseMetrics(currentFps,
                            (SystemClock.uptimeMillis() - result.timestampMs()).coerceAtLeast(0),
                            currentGuidance.formScore)
                        repCountText.text = "$repsToShow"
                        exerciseTitleText.text = if (session != null) {
                            "$exName · Set ${session.currentSet}/${intent.getIntExtra(EXTRA_WORKOUT_SETS, 3)}"
                        } else {
                            exName
                        }

                        val hasWrongPosture = currentGuidance.joints.any {
                            it.state == PostureVisualState.WRONG || it.state == PostureVisualState.WARNING
                        }
                        if (currentLiftRes != null) {
                            when {
                                currentGuidance.joints.any { it.state == PostureVisualState.WRONG } ->
                                    showFeedback(currentLiftRes.message, 0xffffb4ab.toInt(), 0xff482925.toInt())
                                hasWrongPosture ->
                                    showFeedback(currentLiftRes.message, 0xffffd780.toInt(), 0xff48361d.toInt())
                                else -> showTrackingPrompt(currentLiftRes.message)
                            }
                        } else if (hasWrongPosture) {
                            val alertMsg = when {
                                currentExercise == ExerciseType.SQUAT && currentGuidance.joints.any { it.landmarkIndex in 29..30 } ->
                                    "Keep your heels down. Shorten the squat if needed."
                                currentExercise == ExerciseType.SQUAT && currentGuidance.joints.any { it.landmarkIndex in intArrayOf(11, 12) } ->
                                    "Lift your chest and brace your core"
                                currentExercise == ExerciseType.SQUAT && currentGuidance.joints.any { it.landmarkIndex in intArrayOf(23, 24, 25, 26) } ->
                                    "Sit your hips back and down as far as you can keep your feet flat"
                                currentExercise == ExerciseType.PUSH_UP && currentGuidance.joints.any { it.landmarkIndex in intArrayOf(23, 24) } ->
                                    "Keep your shoulders, hips and ankles in line"
                                currentExercise == ExerciseType.PUSH_UP && currentGuidance.joints.any { it.landmarkIndex in intArrayOf(13, 14, 15, 16) } ->
                                    "Straighten your arms at the top"
                                else -> "Adjust the joints highlighted in red"
                            }
                            showFeedback(alertMsg, 0xffffb4ab.toInt(), 0xff482925.toInt())
                        } else if (currentSquatRes?.phase == SquatExercisePhase.NOT_READY && currentSetup.canScore) {
                            showTrackingPrompt("Stand tall to start the rep count")
                        } else if (currentGuidance.formScore != null) {
                            val goodMsg = if (currentExercise == ExerciseType.SQUAT &&
                                currentSquatRes?.phase == SquatExercisePhase.BOTTOM &&
                                currentSquatRes.normalizedDepth >= SquatPostureEvaluator.MIN_DEPTH_LEG_LENGTHS) {
                                "Good depth. Drive up."
                            } else {
                                "Good form. Keep going."
                            }
                            showFeedback(goodMsg, WorkoutUi.ACCENT, 0xff293b25.toInt())
                        } else {
                            showTrackingPrompt(currentSetup.trackingMessage())
                        }
                    }

                    if (session == null) {
                        exerciseText.text = compactDisplay
                    } else {
                        synchronized(exerciseLock) {
                            exerciseText.text = when (session.state) {
                                WorkoutSessionState.ACTIVE_SET ->
                                    "${activeExercise.label.uppercase()}   " +
                                        "Set ${session.currentSet}/${intent.getIntExtra(EXTRA_WORKOUT_SETS, 3)}   " +
                                        "Rep ${session.currentRep}/${intent.getIntExtra(EXTRA_WORKOUT_REPS, 10)}"
                                WorkoutSessionState.SET_COMPLETE -> "SET ${session.currentSet} COMPLETE"
                                WorkoutSessionState.WORKOUT_COMPLETE -> "WORKOUT COMPLETE"
                                WorkoutSessionState.NOT_STARTED -> "Preparing workout"
                            }
                            nextSetButton.visibility = if (session.state == WorkoutSessionState.SET_COMPLETE)
                                View.VISIBLE else View.GONE
                            if (session.state == WorkoutSessionState.WORKOUT_COMPLETE && !workoutResultsOpened) {
                                workoutResultsOpened = true
                                WorkoutResultStore.latest = session.result()
                                startActivity(Intent(this, WorkoutResultsActivity::class.java))
                                finish()
                            }
                        }
                    }

                    exerciseText.setTextColor(Color.WHITE)
                }
            }
        }


        // =====================================================
        // FPS
        // =====================================================

        val latency =
            SystemClock.uptimeMillis() -
                    result.timestampMs()


        if (
            elapsed >=
            1000
        ) {
            val poseText = if (poseDetected) "YES" else "NO"


            val fps =
                poseFrameCount *
                        1000f /
                        elapsed

Log.i(
    "PosePerformance",
    "FPS=${"%.2f".format(Locale.US, fps)}, " +
    "Latency=${latency}ms"
)
            poseFrameCount =
                0


            fpsWindowStart =
                currentTime



            // =================================================
            // DEBUG LOG FOR SELECTED EXERCISE
            // =================================================

            when (activeExercise) {

                ExerciseType.SQUAT -> {

                    if (
                        squatResult !=
                        null
                    ) {

                        Log.d(
                            TAG,

                            "Exercise=SQUAT " +
                                    "FPS=${"%.1f".format(fps)} " +
                                    "Pose=$poseText " +
                                    "Reps=${squatResult!!.repCount} " +
                                    "Phase=${squatResult!!.phase} " +
                                    "Side=${squatResult!!.selectedSide} " +
                                    "Valid=${squatResult!!.bodyVisible} " +
                                    "HipRaw=${squatResult!!.rawHipSignal} " +
                                    "HipSmooth=${squatResult!!.smoothedHipSignal} " +
                                    "Flex=${squatResult!!.kneeFlexion} " +
                                    "Velocity=${squatResult!!.movementVelocity} " +
                                    "Baseline=${squatResult!!.standingBaseline} " +
                                    "Feedback=${squatResult!!.feedback}"
                        )
                    }
                }


                ExerciseType.PUSH_UP -> {

                    if (
                        pushUpResult !=
                        null
                    ) {

                        Log.d(
                            TAG,

                            "Exercise=PUSH_UP " +
                                    "FPS=${"%.1f".format(fps)} " +
                                    "Pose=$poseText " +
                                    "Reps=${pushUpResult!!.repCount} " +
                                    "Phase=${pushUpResult!!.phase} " +
                                    "Elbow=${"%.1f".format(pushUpResult!!.averageElbowAngle)} " +
                                    "Difference=${"%.1f".format(pushUpResult!!.elbowDifference)} " +
                                    "Feedback=${pushUpResult!!.feedback}"
                        )
                    }
                }
                ExerciseType.DEADLIFT, ExerciseType.BENCH_PRESS -> Unit
            }


            if (
                squatResult ==
                null &&
                pushUpResult ==
                null
            ) {

                Log.d(
                    TAG,

                    "Exercise=$activeExercise " +
                            "FPS=${"%.1f".format(fps)} " +
                            "Pose=$poseText " +
                            "Landmarks=${rawLandmarks?.size ?: 0} " +
                            "Latency=${latency}ms"
                )
            }
        }
    }


    // =========================================================
    // CLEANUP
    // =========================================================

    private fun personMask(result: PoseLandmarkerResult): ((Double, Double) -> Boolean)? {
        val mask = result.segmentationMasks().orElse(emptyList()).firstOrNull() ?: return null
        val width = mask.width
        val height = mask.height
        val pixels = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
        if (width <= 0 || height <= 0 || pixels.remaining() < width * height) return null
        return { x, y -> pixels.get((y * height).toInt() * width + (x * width).toInt()) >= .55f }
    }

    private fun updatePoseMetrics(fps: Float?, latencyMs: Long?, formScore: Int?) {
        val frameRate = fps?.let { String.format(Locale.US, "%.1f", it) } ?: "—"
        val latency = latencyMs?.let { "$it ms" } ?: "—"
        val form = formScore?.let { "$it%" } ?: "—"
        poseMetricValues[0].text = frameRate
        poseMetricValues[1].text = latency
        poseMetricValues[2].text = form
    }

    private fun showTrackingPrompt(message: String) {
        showFeedback(message, Color.WHITE, 0xff2c3832.toInt())
    }

    private fun showFeedback(message: String, textColor: Int, backgroundColor: Int) {
        if (feedbackCardText.text.toString() == message && feedbackCardText.currentTextColor == textColor) return
        feedbackCardText.text = message
        feedbackCardText.setTextColor(textColor)
        feedbackCardText.background = WorkoutUi.surface(this, backgroundColor, 12)
    }

    override fun onStart() {
        super.onStart()
        uiHandler.postDelayed(poseWatchdog, 300)
    }

    override fun onStop() {
        uiHandler.removeCallbacks(poseWatchdog)
        lastPoseUiMs = 0
        val setup = synchronized(exerciseLock) {
            exerciseSession++
            resetCoaching()
            poseTemporalFilter.reset()
            squatExercise.onPoseLost(SystemClock.uptimeMillis())
            pushUpExercise.onPoseLost()
            pushUpRepStartMs = -1L
            pushUpRepMinElbow = Double.POSITIVE_INFINITY
            setupController.onTrackingLost()
        }
        synchronized(frameGeometry) { frameGeometry.clear() }
        if (::skeletonOverlay.isInitialized) skeletonOverlay.clear()
        if (::guideOverlay.isInitialized) guideOverlay.show(currentProfile(), setup)
        if (::poseMetricValues.isInitialized) updatePoseMetrics(null, null, null)
        super.onStop()
    }

    override fun onDestroy() {

        super.onDestroy()


        if (
            ::cameraExecutor
                .isInitialized
        ) {

            cameraExecutor.execute {

                poseLandmarker
                    ?.close()


                poseLandmarker =
                    null
            }


            cameraExecutor.shutdown()
        }
    }
}

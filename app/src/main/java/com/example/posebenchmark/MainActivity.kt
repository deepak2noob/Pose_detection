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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView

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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout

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
    private val setupController = ExerciseSetupController()
    private val poseTemporalFilter = PoseTemporalFilter()

    private lateinit var exerciseSelector: TextView
    private lateinit var repCountText: TextView
    private lateinit var repLabelText: TextView
    private lateinit var feedbackCardText: TextView
    private lateinit var nextSetButton: Button
    private var workoutPlan: WorkoutExercise? = null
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


        private const val CAMERA_CONTROL_COLOR = 0xbb101413.toInt()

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

                showTrackingPrompt("Camera permission is required")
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
            val plan = WorkoutExercise(exercise, sets, reps)
            workoutPlan = plan
            workoutSession = WorkoutSessionManager(plan).apply { start(SystemClock.uptimeMillis()) }
        }


        showCameraScreen()
        updateExerciseOrientation()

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
    // CAMERA SCREEN
    // =========================================================

    private fun showCameraScreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        skeletonOverlay = SkeletonOverlay(this)
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(skeletonOverlay, FrameLayout.LayoutParams(-1, -1))

        // Insets affect the controls without changing the camera or pose coordinates.
        val controls = FrameLayout(this)
        root.addView(controls, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(controls) { view, insets ->
            val safeArea = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom)
            insets
        }
        controls.addView(cameraToolbar(), FrameLayout.LayoutParams(-1, uiDp(48), Gravity.TOP).apply {
            setMargins(uiDp(12), uiDp(10), uiDp(12), 0)
        })

        guideOverlay = ExerciseGuideOverlay(this)
        controls.addView(guideOverlay, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.END).apply {
            setMargins(uiDp(12), uiDp(64), uiDp(12), uiDp(114))
        })
        guideOverlay.show(currentProfile(), SetupDisplay())

        controls.addView(cameraProgress(), FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(uiDp(12), 0, uiDp(12), uiDp(14))
        })
        setContentView(root)
        WindowCompat.getInsetsController(window, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        updateSelectorUi()
        updateRepDisplay(0, workoutSession?.currentSet)
    }

    private fun cameraToolbar() = FrameLayout(this).apply {
        val back = cameraControl("\u2190").apply {
            contentDescription = "Back"
            textSize = 24f
            setPadding(0, 0, 0, 0)
            setOnClickListener { finish() }
        }
        addView(back, FrameLayout.LayoutParams(uiDp(48), uiDp(48), Gravity.START))

        val cameraSwitch = ImageButton(this@MainActivity).apply {
            setImageResource(R.drawable.ic_switch_camera)
            contentDescription = "Switch front/back camera"
            setColorFilter(Color.WHITE)
            background = WorkoutUi.control(this@MainActivity, CAMERA_CONTROL_COLOR, 24)
            setOnClickListener { switchCamera() }
        }
        addView(cameraSwitch, FrameLayout.LayoutParams(uiDp(48), uiDp(48), Gravity.END))

        exerciseSelector = if (workoutSession == null) cameraControl("").apply {
            setOnClickListener { anchor ->
                PopupMenu(this@MainActivity, anchor).apply {
                    ExerciseType.entries.forEachIndexed { index, exercise ->
                        menu.add(0, index, index, exercise.label)
                    }
                    setOnMenuItemClickListener { item ->
                        selectExercise(ExerciseType.entries[item.itemId])
                        true
                    }
                    show()
                }
            }
        } else cameraLabel(14f, Color.WHITE).apply {
            setPadding(uiDp(16), 0, uiDp(16), 0)
            background = WorkoutUi.surface(this@MainActivity, CAMERA_CONTROL_COLOR, 24)
        }
        addView(exerciseSelector, FrameLayout.LayoutParams(-2, uiDp(48), Gravity.CENTER_HORIZONTAL).apply {
            setMargins(uiDp(52), 0, uiDp(52), 0)
        })
    }

    private fun cameraProgress() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        feedbackCardText = cameraLabel(14f, Color.WHITE).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(uiDp(12), uiDp(8), uiDp(12), uiDp(8))
        }
        addView(feedbackCardText, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = uiDp(8)
        })
        showTrackingPrompt("Looking for you...")

        nextSetButton = cameraControl("Start next set").apply {
            setTextColor(WorkoutUi.BG)
            background = WorkoutUi.control(this@MainActivity, WorkoutUi.ACCENT, 24)
            visibility = View.GONE
            setOnClickListener {
                synchronized(exerciseLock) {
                    val session = workoutSession
                    if (session?.state == WorkoutSessionState.SET_COMPLETE) {
                        squatExercise.resetSession()
                        pushUpExercise.resetSession()
                        resetCoaching()
                        pushUpRepStartMs = -1L
                        pushUpRepMinElbow = Double.POSITIVE_INFINITY
                        session.startNextSet(SystemClock.uptimeMillis())
                        updateRepDisplay(0, session.currentSet)
                    }
                }
                visibility = View.GONE
            }
        }
        addView(nextSetButton, LinearLayout.LayoutParams(-2, uiDp(48)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = uiDp(8)
        })

        val repCounter = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = WorkoutUi.surface(this@MainActivity, CAMERA_CONTROL_COLOR, 24)
            setPadding(uiDp(14), uiDp(8), uiDp(14), uiDp(8))
        }
        repCountText = cameraLabel(24f, Color.WHITE)
        repCounter.addView(repCountText)
        repLabelText = cameraLabel(11f, WorkoutUi.ACCENT).apply {
            setPadding(uiDp(8), 0, 0, 0)
            letterSpacing = .06f
        }
        repCounter.addView(repLabelText)
        addView(repCounter, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
    }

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


        lastPoseUiMs = 0
        skeletonOverlay.clear()
        guideOverlay.show(currentProfile(), SetupDisplay())
        showTrackingPrompt("Looking for you...")
        updateSelectorUi()
        updateRepDisplay(0)
        updateExerciseOrientation()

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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::previewView.isInitialized) return
        cameraBinding++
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
            previewView.doOnNextLayout { startCamera() }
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

    private fun cameraControl(label: String) = Button(this).apply {
        text = label
        textSize = 14f
        isAllCaps = false
        setTextColor(Color.WHITE)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        minWidth = 0
        minHeight = 0
        setPadding(uiDp(16), 0, uiDp(16), 0)
        backgroundTintList = null
        background = WorkoutUi.control(this@MainActivity, CAMERA_CONTROL_COLOR, 24)
    }

    private fun updateSelectorUi() {
        val name = selectedExercise.label
        val canSwitch = workoutSession == null
        exerciseSelector.text = if (canSwitch) "$name  \u25BE" else name
        exerciseSelector.contentDescription = if (canSwitch) "$name. Choose exercise" else name
    }

    private fun updateRepDisplay(reps: Int, set: Int? = null) {
        val plan = workoutPlan
        val count = if (plan != null) "$reps/${plan.reps}" else reps.toString()
        val label = if (plan != null && set != null) "REPS  \u00b7  SET $set/${plan.sets}" else "REPS"
        if (repCountText.text != count) repCountText.text = count
        if (repLabelText.text != label) repLabelText.text = label
    }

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

                showTrackingPrompt("Unable to start pose tracking")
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


                showTrackingPrompt("Unable to start camera")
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

        /*
         * Remember which exercise was used for this specific
         * pose result.
         */
        val activeExercise: ExerciseType
        val activeSession: Long
        var activeGuidance = PostureGuidance()
        var liftSetupPrompt: String? = null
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
                            pushUpResult!!, result.timestampMs(), frameWidth, frameHeight)
                    }
                    ExerciseType.DEADLIFT, ExerciseType.BENCH_PRESS -> {
                        val lift = if (activeExercise == ExerciseType.DEADLIFT) {
                            deadliftCoaching.analyze(landmarks, frameWidth, frameHeight,
                                result.timestampMs(), personMask(result))
                        } else {
                            benchPressCoaching.analyze(landmarks,
                                result.worldLandmarks().firstOrNull().orEmpty(), result.timestampMs())
                        }
                        if (lift.needsSetup) liftSetupPrompt = lift.message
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
            val currentGuidance = activeGuidance
            val currentLiftSetupPrompt = liftSetupPrompt
            val currentSetup = activeSetup
            val currentExercise = activeExercise

            val quickReps = when (activeExercise) {
                ExerciseType.SQUAT -> lastSquatReps
                ExerciseType.PUSH_UP -> lastPushUpReps
                ExerciseType.DEADLIFT, ExerciseType.BENCH_PRESS -> lastLiftReps
            }
            runOnUiThread {
                if (exerciseSession != activeSession) return@runOnUiThread

                val hasPostureCue = currentGuidance.joints.any {
                    it.state == PostureVisualState.WRONG || it.state == PostureVisualState.WARNING
                }
                when {
                    hasPostureCue && currentExercise == ExerciseType.DEADLIFT ->
                        showFeedback("\u2161", 0xffffd780.toInt(), 0xff48361d.toInt(),
                            "Pause. Set the weight down and reset your posture.")
                    hasPostureCue -> feedbackCardText.visibility = View.GONE
                    currentSquatRes?.phase == SquatExercisePhase.NOT_READY && currentSetup.canScore ->
                        showTrackingPrompt("Stand tall to start counting")
                    !currentSetup.canScore && !guideOverlay.isExpanded ->
                        showTrackingPrompt(currentSetup.trackingMessage())
                    currentLiftSetupPrompt != null -> showTrackingPrompt(currentLiftSetupPrompt)
                    else -> feedbackCardText.visibility = View.GONE
                }

                val session = workoutSession
                if (session == null) {
                    updateRepDisplay(quickReps)
                } else {
                    synchronized(exerciseLock) {
                        updateRepDisplay(session.currentRep, session.currentSet)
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
            }
        }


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

    private fun showTrackingPrompt(message: String) {
        showFeedback(message, Color.WHITE, CAMERA_CONTROL_COLOR)
    }

    private fun showFeedback(
        message: String, textColor: Int, backgroundColor: Int, description: String? = null
    ) {
        feedbackCardText.visibility = View.VISIBLE
        if (feedbackCardText.text.toString() == message && feedbackCardText.currentTextColor == textColor) return
        feedbackCardText.gravity = if (description == null) Gravity.START or Gravity.CENTER_VERTICAL
            else Gravity.CENTER
        feedbackCardText.textSize = if (description == null) 14f else 24f
        feedbackCardText.contentDescription = description
        feedbackCardText.text = message
        feedbackCardText.setTextColor(textColor)
        feedbackCardText.background = WorkoutUi.surface(this, backgroundColor, 18)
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

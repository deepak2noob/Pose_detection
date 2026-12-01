package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark

enum class TrackingBodyPart(val label: String, vararg val landmarks: Int) {
    EAR("ear", 7),
    SHOULDER("shoulder", 11),
    ELBOW("elbow", 13),
    WRIST("hand", 15),
    HIP("hip", 23),
    KNEE("knee", 25),
    ANKLE("ankle", 27),
    LOWER_LEG("knee or ankle", 25, 27)
}

data class ExerciseProfile(
    val exercise: ExerciseType,
    val requiredParts: List<TrackingBodyPart>,
    val requiresBothSides: Boolean = false
) {
    companion object {
        val SQUAT = ExerciseProfile(ExerciseType.SQUAT, listOf(
            TrackingBodyPart.HIP, TrackingBodyPart.KNEE, TrackingBodyPart.ANKLE
        ))
        val PUSH_UP = ExerciseProfile(ExerciseType.PUSH_UP, listOf(
            TrackingBodyPart.SHOULDER, TrackingBodyPart.ELBOW, TrackingBodyPart.WRIST,
            TrackingBodyPart.HIP, TrackingBodyPart.LOWER_LEG
        ))
        val DEADLIFT = ExerciseProfile(ExerciseType.DEADLIFT, listOf(
            TrackingBodyPart.EAR, TrackingBodyPart.SHOULDER, TrackingBodyPart.HIP
        ))
        val BENCH_PRESS = ExerciseProfile(ExerciseType.BENCH_PRESS, listOf(
            TrackingBodyPart.SHOULDER, TrackingBodyPart.ELBOW, TrackingBodyPart.WRIST,
            TrackingBodyPart.HIP
        ), requiresBothSides = true)

        fun forExercise(exercise: ExerciseType) = when (exercise) {
            ExerciseType.SQUAT -> SQUAT
            ExerciseType.PUSH_UP -> PUSH_UP
            ExerciseType.DEADLIFT -> DEADLIFT
            ExerciseType.BENCH_PRESS -> BENCH_PRESS
        }
    }
}

data class SetupDisplay(
    val placementLocked: Boolean = false,
    val canScore: Boolean = false,
    val missingParts: List<TrackingBodyPart> = emptyList(),
    val personLost: Boolean = false,
    val requiresBothSides: Boolean = false
) {
    fun trackingMessage(): String {
        if (personLost) return "Camera cannot see you"
        if (missingParts.isNotEmpty()) {
            val parts = missingParts.map { it.label }
            val names = if (parts.size == 1) parts.single()
                else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
            val sides = if (requiresBothSides) "on both sides" else "on one side"
            return "Show your $names $sides"
        }
        return if (placementLocked) "Tracking your movement" else "Looking for you..."
    }
}

/** Person lock controls the guide. Landmark coverage controls exercise scoring. */
class ExerciseSetupController {
    companion object {
        const val MISSING_PROMPT_DELAY_MS = 500L
        private const val MIN_VISIBILITY = PoseTemporalFilter.MIN_VISIBILITY
        private val BODY_LANDMARKS = intArrayOf(11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28)
    }

    private var lastTimestamp = -1L
    private var missingSince = -1L
    private var lastMissing = emptyList<TrackingBodyPart>()
    private var lastPersonVisible = false
    private var display = SetupDisplay()

    fun reset() {
        lastTimestamp = -1L
        missingSince = -1L
        lastMissing = emptyList()
        lastPersonVisible = false
        display = SetupDisplay()
    }

    fun onTrackingLost(): SetupDisplay {
        missingSince = -1L
        lastMissing = emptyList()
        lastPersonVisible = false
        display = SetupDisplay(placementLocked = display.placementLocked, personLost = display.placementLocked)
        return display
    }

    fun update(profile: ExerciseProfile, points: List<NormalizedLandmark>?, nowMs: Long): SetupDisplay {
        if (nowMs <= lastTimestamp) return display
        lastTimestamp = nowMs
        val leftMissing = missingParts(profile, points, 0)
        val rightMissing = missingParts(profile, points, 1)
        val missing = when {
            profile.requiresBothSides -> (leftMissing + rightMissing).distinct()
            leftMissing.size <= rightMissing.size -> leftMissing
            else -> rightMissing
        }
        val canScore = missing.isEmpty()
        val visibleCount = BODY_LANDMARKS.count { visible(points, it) }
        val locked = display.placementLocked || visibleCount >= 2
        val personVisible = locked && visibleCount > 0

        if (canScore || missing != lastMissing || personVisible != lastPersonVisible || missingSince < 0) {
            missingSince = nowMs
        }
        lastMissing = missing
        lastPersonVisible = personVisible
        val showPrompt = nowMs - missingSince >= MISSING_PROMPT_DELAY_MS
        display = SetupDisplay(
            placementLocked = locked,
            canScore = canScore,
            missingParts = if (showPrompt && personVisible) missing else emptyList(),
            personLost = showPrompt && locked && !personVisible,
            requiresBothSides = profile.requiresBothSides
        )
        return display
    }

    private fun missingParts(profile: ExerciseProfile, points: List<NormalizedLandmark>?, side: Int) =
        profile.requiredParts.filter { part -> part.landmarks.none { visible(points, it + side) } }

    private fun visible(points: List<NormalizedLandmark>?, index: Int): Boolean {
        val point = points?.getOrNull(index) ?: return false
        val confidence = point.visibility().orElse(0f)
        return point.x() in 0f..1f && point.y() in 0f..1f &&
            confidence.isFinite() && confidence >= MIN_VISIBILITY
    }
}

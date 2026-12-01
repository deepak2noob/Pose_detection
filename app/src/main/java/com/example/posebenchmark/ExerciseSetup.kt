package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark

enum class TrackingBodyPart(val label: String, vararg val landmarks: Int) {
    NOSE("nose", 0),
    EAR("ear", 7),
    SHOULDER("shoulder", 11),
    ELBOW("elbow", 13),
    WRIST("hand", 15),
    HIP("hip", 23),
    KNEE("knee", 25),
    ANKLE("ankle", 27),
    LOWER_LEG("knee or ankle", 25, 27),
    HEEL("heel", 29),
    TOE("toes", 31)
}

data class ExerciseProfile(
    val exercise: ExerciseType,
    val requiredParts: List<TrackingBodyPart>,
    val requiresBothSides: Boolean = false,
    val coachingParts: List<TrackingBodyPart> = requiredParts
) {
    companion object {
        private val squatTracking = listOf(TrackingBodyPart.HIP, TrackingBodyPart.KNEE, TrackingBodyPart.ANKLE)
        val SQUAT = ExerciseProfile(ExerciseType.SQUAT, squatTracking,
            coachingParts = listOf(TrackingBodyPart.SHOULDER) + squatTracking +
                listOf(TrackingBodyPart.HEEL, TrackingBodyPart.TOE))
        private val pushUpUpperBody = listOf(TrackingBodyPart.SHOULDER, TrackingBodyPart.ELBOW,
            TrackingBodyPart.WRIST, TrackingBodyPart.HIP)
        val PUSH_UP = ExerciseProfile(ExerciseType.PUSH_UP, pushUpUpperBody + TrackingBodyPart.LOWER_LEG,
            coachingParts = pushUpUpperBody + TrackingBodyPart.ANKLE)
        private val deadliftTracking = listOf(
            TrackingBodyPart.EAR, TrackingBodyPart.SHOULDER, TrackingBodyPart.HIP
        )
        val DEADLIFT = ExerciseProfile(ExerciseType.DEADLIFT, deadliftTracking,
            coachingParts = listOf(TrackingBodyPart.NOSE) + deadliftTracking)
        val BENCH_PRESS = ExerciseProfile(ExerciseType.BENCH_PRESS, pushUpUpperBody, requiresBothSides = true)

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
    val requiresBothSides: Boolean = false,
    val coachingLandmarksVisible: Boolean = false,
    val missingCoachingParts: List<TrackingBodyPart> = emptyList()
) {
    fun trackingMessage(): String {
        if (personLost) return "Camera cannot see you"
        if (missingParts.isNotEmpty()) {
            val sides = if (requiresBothSides) "on both sides" else "on one side"
            return "Show your ${missingParts.visiblePartNames()} $sides"
        }
        return if (placementLocked) "Tracking your movement" else "Looking for you..."
    }
}

internal fun List<TrackingBodyPart>.visiblePartNames(): String =
    if (size <= 1) firstOrNull()?.label.orEmpty()
    else dropLast(1).joinToString(", ") { it.label } + " and " + last().label

/** Tracks minimum scoring coverage and coverage for the setup guide separately. */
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
        val missing = missingParts(profile.requiredParts, points, profile.requiresBothSides)
        val missingForCoaching = if (profile.coachingParts == profile.requiredParts) missing
            else missingParts(profile.coachingParts, points, profile.requiresBothSides)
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
            requiresBothSides = profile.requiresBothSides,
            coachingLandmarksVisible = canScore && missingForCoaching.isEmpty(),
            missingCoachingParts = if (personVisible) missingForCoaching else emptyList()
        )
        return display
    }

    private fun missingParts(parts: List<TrackingBodyPart>, points: List<NormalizedLandmark>?,
                             bothSides: Boolean): List<TrackingBodyPart> {
        fun missingOnSide(side: Int) = parts.filter { part ->
            val offset = if (part == TrackingBodyPart.NOSE) 0 else side
            part.landmarks.none { visible(points, it + offset) }
        }
        val left = missingOnSide(0)
        val right = missingOnSide(1)
        return when {
            bothSides -> parts.filter { it in left || it in right }
            left.size <= right.size -> left
            else -> right
        }
    }

    private fun visible(points: List<NormalizedLandmark>?, index: Int): Boolean {
        val point = points?.getOrNull(index) ?: return false
        val confidence = point.visibility().orElse(0f)
        return point.x() in 0f..1f && point.y() in 0f..1f &&
            confidence.isFinite() && confidence >= MIN_VISIBILITY
    }
}

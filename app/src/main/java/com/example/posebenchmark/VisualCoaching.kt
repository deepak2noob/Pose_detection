package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** One observable correction. */
data class VisualCue(
    val id: String,
    val state: PostureVisualState,
    val joint: Int,
    val connections: List<Pair<Int, Int>>,
    val direction: CorrectionDirection? = null,
    val target: TargetJointPosition? = null,
    val confidence: Float,
    val timestampMs: Long
)

internal fun postureGuidance(cues: List<VisualCue>, score: Int?) = PostureGuidance(
    joints = cues.map { JointCorrection(it.joint, it.state, it.direction, it.target) },
    connections = cues.flatMap { cue ->
        cue.connections.map { ConnectionCorrection(it.first, it.second, cue.state) }
    },
    formScore = score
)

/** Provisional V1 rules. A camera view cannot establish all aspects of exercise form. */
class VisualCoaching {
    companion object {
        const val PUSH_UP_TOP_ELBOW_WARNING_DEG = 140.0
        const val PUSH_UP_TOP_ELBOW_WRONG_DEG = 130.0
        private const val CONFIRM_FRAMES = 3
    }

    private val squatEvaluator = SquatPostureEvaluator()
    private var pushUpHipFrames = 0
    private var pushUpElbowFrames = 0

    fun reset() {
        squatEvaluator.reset()
        pushUpHipFrames = 0
        pushUpElbowFrames = 0
    }

    fun squat(points: List<NormalizedLandmark>, width: Int, height: Int,
              result: SquatExerciseResult, timestampMs: Long): PostureGuidance {
        return squatEvaluator.evaluate(points, width, height, result, timestampMs)
    }

    fun pushUp(points: List<NormalizedLandmark>, visual: PushUpAnalysis,
               result: PushUpExerciseResult, timestampMs: Long,
               width: Int = 1, height: Int = 1): PostureGuidance {
        val candidates = ArrayList<VisualCue>()
        val hipJoint = visual.guidance.joints.firstOrNull()
            ?.takeIf { visual.trackingState == ExerciseTrackingState.READY }
        var hipState: PostureVisualState? = null
        if (hipJoint != null) {
            pushUpHipFrames = if (hipJoint.state == PostureVisualState.WRONG)
                pushUpHipFrames + 1 else 0
            val state = if (hipJoint.state == PostureVisualState.WRONG &&
                pushUpHipFrames < CONFIRM_FRAMES) PostureVisualState.WARNING else hipJoint.state
            val hip = points.getOrNull(hipJoint.landmarkIndex)
            val confidence = hip?.visibility()?.orElse(0f) ?: 0f
            if (confidence >= 0.6f) hipState = state
            if (confidence >= 0.6f && state != PostureVisualState.GOOD) candidates += VisualCue("hip_line", state,
                hipJoint.landmarkIndex,
                visual.guidance.connections.map { it.startIndex to it.endIndex },
                hipJoint.direction,
                hipJoint.target,
                confidence, timestampMs)
        } else pushUpHipFrames = 0

        val offset = if (result.activeSide == PushUpSide.RIGHT) 1 else 0
        val elbow = points.getOrNull(13 + offset)
        val confidence = elbow?.visibility()?.orElse(0f) ?: 0f
        val elbowRuleAvailable = result.bodyVisible && result.phase == PushUpPhase.TOP &&
            result.activeSide != null && confidence >= 0.6f &&
            result.averageElbowAngle.isFinite()
        var elbowState: PostureVisualState? = null
        if (elbowRuleAvailable) {
            val angle = result.averageElbowAngle
            pushUpElbowFrames = if (angle < PUSH_UP_TOP_ELBOW_WRONG_DEG)
                pushUpElbowFrames + 1 else 0
            val state = when {
                pushUpElbowFrames >= CONFIRM_FRAMES -> PostureVisualState.WRONG
                angle < PUSH_UP_TOP_ELBOW_WARNING_DEG -> PostureVisualState.WARNING
                else -> PostureVisualState.GOOD
            }
            elbowState = state
            if (state != PostureVisualState.GOOD) {
                val bones = listOf((11 + offset) to (13 + offset), (13 + offset) to (15 + offset))
                candidates += VisualCue("top_elbow", state, 13 + offset, bones,
                    confidence = confidence, timestampMs = timestampMs)
                // With the hand planted, show where the shoulder moves to open the elbow.
                val shoulder = points.getOrNull(11 + offset)
                val wrist = points.getOrNull(15 + offset)
                if (shoulder != null && elbow != null && wrist != null &&
                    shoulder.visibility().orElse(0f) >= .6f && wrist.visibility().orElse(0f) >= .6f) {
                    elbowExtensionTarget(shoulder, elbow, wrist, width, height)?.let { target ->
                        candidates += VisualCue("top_shoulder_target", PostureVisualState.NORMAL,
                            11 + offset, emptyList(),
                            target = target, confidence = confidence, timestampMs = timestampMs)
                    }
                }
            }
        } else pushUpElbowFrames = 0

        return postureGuidance(candidates, formScore(hipState, elbowState))
    }

    private fun elbowExtensionTarget(
        shoulder: NormalizedLandmark, elbow: NormalizedLandmark, wrist: NormalizedLandmark,
        width: Int, height: Int
    ): TargetJointPosition? {
        if (width <= 0 || height <= 0) return null
        val upperX = (shoulder.x() - elbow.x()).toDouble() * width
        val upperY = (shoulder.y() - elbow.y()).toDouble() * height
        val lowerX = (wrist.x() - elbow.x()).toDouble() * width
        val lowerY = (wrist.y() - elbow.y()).toDouble() * height
        val length = hypot(upperX, upperY)
        if (length <= 0 || hypot(lowerX, lowerY) <= 0) return null
        val wristAngle = atan2(lowerY, lowerX)
        val rawBend = atan2(upperY, upperX) - wristAngle
        val bend = atan2(sin(rawBend), cos(rawBend))
        val goal = PUSH_UP_TOP_ELBOW_WARNING_DEG * PI / 180
        if (kotlin.math.abs(bend) >= goal) return null
        val targetAngle = wristAngle + Math.copySign(goal, bend)
        return TargetJointPosition(
            elbow.x() + (length * cos(targetAngle) / width).toFloat(),
            elbow.y() + (length * sin(targetAngle) / height).toFloat()
        )
    }
}

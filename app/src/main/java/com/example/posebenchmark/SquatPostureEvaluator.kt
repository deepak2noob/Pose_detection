package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Side-view cues based on ACE's bodyweight squat guidance. Thresholds are app heuristics. */
class SquatPostureEvaluator {
    companion object {
        const val MIN_DEPTH_LEG_LENGTHS = .20
        const val STANDING_TORSO_WARNING_DEG = 30.0
        const val STANDING_TORSO_WRONG_DEG = 40.0
        private const val EXCESS_LEAN_WARNING_DEG = 20.0
        private const val EXCESS_LEAN_WRONG_DEG = 30.0
        private const val HEEL_LIFT_WARNING_DEG = 12.0
        private const val HEEL_LIFT_WRONG_DEG = 18.0
        const val ISSUE_ACTIVATION_MS = 250L
        const val ISSUE_CLEAR_MS = 200L
        private const val MIN_VISIBILITY = .60f
    }

    private val depthIssue = PersistentIssue()
    private val torsoIssue = PersistentIssue()
    private val heelIssue = PersistentIssue()
    private var trackedSide: String? = null
    private var standingFootPitch: Double? = null

    fun reset() {
        depthIssue.reset()
        torsoIssue.reset()
        heelIssue.reset()
        trackedSide = null
        standingFootPitch = null
    }

    fun evaluate(points: List<NormalizedLandmark>, width: Int, height: Int,
                 result: SquatExerciseResult, timeMs: Long): PostureGuidance {
        if (!result.bodyVisible || result.selectedSide == null || points.size < 29 ||
            width <= 0 || height <= 0) {
            reset()
            return PostureGuidance()
        }
        if (trackedSide != result.selectedSide) {
            reset()
            trackedSide = result.selectedSide
        }
        val side = if (result.selectedSide == "RIGHT") 1 else 0
        val shoulder = points.getOrNull(11 + side) ?: return PostureGuidance()
        val hip = points.getOrNull(23 + side) ?: return PostureGuidance()
        val knee = points.getOrNull(25 + side) ?: return PostureGuidance()
        val ankle = points.getOrNull(27 + side) ?: return PostureGuidance()
        val confidence = minOf(hip.visibility().orElse(0f), knee.visibility().orElse(0f),
            ankle.visibility().orElse(0f))
        if (confidence < MIN_VISIBILITY) {
            reset()
            return PostureGuidance()
        }

        val depthEvidence = result.shallowBottom &&
            result.normalizedDepth in .08..<MIN_DEPTH_LEG_LENGTHS &&
            result.legLengthPx.isFinite()
        val depthState = depthIssue.update(depthEvidence, timeMs)
        val depthCue = if (depthState != null) {
            val target = if (depthEvidence) {
                val drop = (MIN_DEPTH_LEG_LENGTHS - result.normalizedDepth) * result.legLengthPx
                TargetJointPosition(hip.x(), hip.y() + (drop / height).toFloat())
            } else null
            VisualCue("squat_depth", depthState, 23 + side,
                listOf((23 + side) to (25 + side)), CorrectionDirection.DOWN.takeIf { depthEvidence },
                target, confidence, timeMs)
        } else null

        val standing = result.phase == SquatExercisePhase.STANDING &&
            result.kneeFlexion <= 25.0
        val moving = result.phase == SquatExercisePhase.DESCENDING ||
            result.phase == SquatExercisePhase.BOTTOM ||
            result.phase == SquatExercisePhase.ASCENDING
        // Compare sagittal inclinations so ordinary forward lean with the shins is allowed.
        val shinInclination = Math.toDegrees(atan2(
            abs(knee.x() - ankle.x()).toDouble() * width,
            (ankle.y() - knee.y()).toDouble() * height
        ))
        val torsoMeasure = if (standing) result.torsoInclinationDeg
            else result.torsoInclinationDeg - shinInclination
        val warning = if (standing) STANDING_TORSO_WARNING_DEG else EXCESS_LEAN_WARNING_DEG
        val wrong = if (standing) STANDING_TORSO_WRONG_DEG else EXCESS_LEAN_WRONG_DEG
        val shoulderConfidence = shoulder.visibility().orElse(0f)
        val torsoAvailable = (standing || (moving && result.normalizedDepth > .06)) &&
            torsoMeasure.isFinite() && shoulderConfidence >= MIN_VISIBILITY
        val torsoEvidence = torsoAvailable && torsoMeasure >= warning
        if (shoulderConfidence < MIN_VISIBILITY) torsoIssue.reset()
        val torsoState = torsoIssue.update(torsoEvidence, timeMs, torsoMeasure >= wrong)
        val torsoCue = if (torsoState != null) {
            val direction = if (shoulder.x() > hip.x()) CorrectionDirection.LEFT
                else CorrectionDirection.RIGHT
            val dx = (shoulder.x() - hip.x()).toDouble() * width
            val dy = (shoulder.y() - hip.y()).toDouble() * height
            val length = hypot(dx, dy)
            val goal = Math.toRadians(if (standing) warning else shinInclination + warning)
            val actualLean = atan2(abs(dx), -dy)
            val target = if (torsoEvidence && actualLean > goal) {
                TargetJointPosition(
                    hip.x() + (Math.copySign(length * sin(goal), dx) / width).toFloat(),
                    hip.y() - (length * cos(goal) / height).toFloat()
                )
            } else null
            VisualCue("squat_torso", torsoState, 11 + side,
                listOf((11 + side) to (23 + side)), direction.takeIf { torsoEvidence }, target,
                minOf(confidence, shoulderConfidence), timeMs)
        } else null

        val heelIndex = 29 + side
        val toeIndex = 31 + side
        val heel = points.getOrNull(heelIndex)
        val toe = points.getOrNull(toeIndex)
        val footConfidence = minOf(heel?.visibility()?.orElse(0f) ?: 0f,
            toe?.visibility()?.orElse(0f) ?: 0f)
        val footPitch = if (heel != null && toe != null && footConfidence >= MIN_VISIBILITY &&
            abs(toe.x() - heel.x()) >= .015f) {
            Math.toDegrees(atan2((toe.y() - heel.y()).toDouble() * height,
                abs(toe.x() - heel.x()).toDouble() * width)).takeIf { it.isFinite() }
        } else null
        if (standing && footPitch != null) standingFootPitch = footPitch
        val heelLift = standingFootPitch?.let { baseline -> footPitch?.minus(baseline) }
        val heelAvailable = moving && heelLift != null
        val heelState = if (heelAvailable) {
            heelIssue.update(heelLift >= HEEL_LIFT_WARNING_DEG, timeMs,
                heelLift >= HEEL_LIFT_WRONG_DEG)
        } else {
            heelIssue.reset()
            null
        }
        val heelTarget = if (heel != null && toe != null && heelLift != null &&
            heelLift >= HEEL_LIFT_WARNING_DEG) {
            val dx = (heel.x() - toe.x()).toDouble() * width
            val length = hypot(dx, (heel.y() - toe.y()).toDouble() * height)
            val pitch = Math.toRadians(standingFootPitch ?: 0.0)
            TargetJointPosition(
                toe.x() + (Math.copySign(length * cos(pitch), dx) / width).toFloat(),
                toe.y() - (length * sin(pitch) / height).toFloat()
            )
        } else null
        val heelCue = heelState?.let {
            VisualCue("squat_heel", it, heelIndex, listOf(heelIndex to toeIndex),
                CorrectionDirection.DOWN.takeIf { heelTarget != null }, target = heelTarget, confidence = footConfidence, timestampMs = timeMs)
        }

        val score = formScore(
            torsoState ?: PostureVisualState.GOOD.takeIf { torsoAvailable },
            heelState ?: PostureVisualState.GOOD.takeIf { heelAvailable },
            depthState ?: PostureVisualState.GOOD.takeIf {
                result.phase == SquatExercisePhase.BOTTOM &&
                    result.normalizedDepth >= MIN_DEPTH_LEG_LENGTHS
            }
        )
        return postureGuidance(
            listOfNotNull(heelCue, torsoCue, depthCue.takeIf { heelCue == null && torsoCue == null }),
            score
        )
    }

    private class PersistentIssue {
        private var activeSince = -1L
        private var strongSince = -1L
        private var clearSince = -1L
        private var confirmed = false

        fun reset() {
            activeSince = -1L; strongSince = -1L; clearSince = -1L; confirmed = false
        }

        fun update(evidence: Boolean, now: Long, strong: Boolean = true): PostureVisualState? {
            if (evidence) {
                clearSince = -1L
                if (activeSince < 0) activeSince = now
                if (strong) {
                    if (strongSince < 0) strongSince = now
                    if (now - strongSince >= ISSUE_ACTIVATION_MS) confirmed = true
                } else strongSince = -1L
                return if (confirmed) PostureVisualState.WRONG else PostureVisualState.WARNING
            }
            if (activeSince < 0) return null
            if (clearSince < 0) clearSince = now
            if (now - clearSince >= ISSUE_CLEAR_MS) {
                reset()
                return null
            }
            return if (confirmed) PostureVisualState.WRONG else PostureVisualState.WARNING
        }
    }
}

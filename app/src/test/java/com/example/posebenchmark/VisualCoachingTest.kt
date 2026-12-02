package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import java.util.Optional
import org.junit.Assert.*
import org.junit.Test

class VisualCoachingTest {
    private fun point(x: Float, y: Float, visibility: Float = 1f) =
        NormalizedLandmark.create(x, y, 0f, Optional.of(visibility), Optional.of(1f))

    @Test fun pushUpHipTurnsRedOnlyAfterSustainedReliableDeviation() {
        val coaching = VisualCoaching()
        val points = MutableList(33) { point(0f, 0f, 0f) }.also { it[23] = point(.5f, .5f) }
        val visual = PushUpAnalysis(ExerciseTrackingState.READY, BodySide.LEFT,
            guidance = PostureGuidance(
                listOf(JointCorrection(23, PostureVisualState.WRONG, CorrectionDirection.UP)),
                listOf(ConnectionCorrection(11, 23, PostureVisualState.WRONG))))
        val movement = PushUpExerciseResult(true, PushUpSide.LEFT, PushUpPhase.TOP, 0,
            160.0, 0.0, 160.0, 0.0, 0.0, 170.0, true, "")
        assertEquals(PostureVisualState.WARNING,
            coaching.pushUp(points, visual, movement, 100).joints.single().state)
        coaching.pushUp(points, visual, movement, 150)
        val incorrect = coaching.pushUp(points, visual, movement, 200)
        assertEquals(PostureVisualState.WRONG, incorrect.joints.single().state)
        assertEquals(0, incorrect.formScore)
        val unavailable = coaching.pushUp(points, PushUpAnalysis(ExerciseTrackingState.NOT_READY),
            movement, 250)
        assertTrue(unavailable.joints.isEmpty())
        assertNull(unavailable.formScore)
    }

    @Test fun pushUpExtensionTargetOpensElbowInNonSquareFrame() {
        val points = MutableList(33) { point(0f, 0f, 0f) }.also {
            it[11] = point(.40f, .50f)
            it[13] = point(.50f, .50f)
            it[15] = point(.50f, .70f)
        }
        val movement = PushUpExerciseResult(true, PushUpSide.LEFT, PushUpPhase.TOP, 0,
            90.0, 0.0, 90.0, 0.0, 0.0, 170.0, true, "")
        val guidance = VisualCoaching().pushUp(points, PushUpAnalysis(ExerciseTrackingState.READY),
            movement, 100, width = 1000, height = 500)
        val target = guidance.joints.single { it.landmarkIndex == 11 }.target!!
        val dx = (target.x - .5f) * 1000
        val dy = (target.y - .5f) * 500
        assertEquals(100f, kotlin.math.hypot(dx, dy), .01f)
        assertEquals(140.0, Math.toDegrees(kotlin.math.atan2(-dx.toDouble(), dy.toDouble())), .01)
    }

    @Test fun squatStandingTorsoCueIsLocalizedAndRecovers() {
        val coaching = VisualCoaching()
        val points = MutableList(33) { point(0f, 0f, 0f) }.also {
            it[11] = point(.90f, .20f)
            it[23] = point(.50f, .50f)
            it[25] = point(.50f, .70f)
            it[27] = point(.50f, .90f)
        }
        val result = SquatExerciseResult(true, SquatExercisePhase.STANDING, 0,
            "LEFT", .8, .8, 10.0, 0.0, .8, "",
            torsoInclinationDeg = 53.0)
        coaching.squat(points, 1000, 1000, result, 100)
        coaching.squat(points, 1000, 1000, result, 250)
        val wrong = coaching.squat(points, 1000, 1000, result, 400)
        assertEquals(PostureVisualState.WRONG, wrong.joints.single().state)
        assertEquals(11, wrong.joints.single().landmarkIndex)
        points[11] = point(.50f, .20f)
        val corrected = result.copy(torsoInclinationDeg = 0.0)
        assertEquals(PostureVisualState.WRONG,
            coaching.squat(points, 1000, 1000, corrected, 450).joints.single().state)
        val recovered = coaching.squat(points, 1000, 1000, corrected, 700)
        assertTrue(recovered.joints.isEmpty())
        assertEquals(100, recovered.formScore)
    }

    @Test fun squatDescentAllowsMatchedLeanAndHighlightsExcessLean() {
        val coaching = VisualCoaching()
        val points = MutableList(33) { point(0f, 0f, 0f) }.also {
            it[11] = point(.65f, .35f)
            it[23] = point(.50f, .55f)
            it[25] = point(.65f, .70f)
            it[27] = point(.50f, .90f)
        }
        val descent = SquatExerciseResult(true, SquatExercisePhase.DESCENDING, 0,
            "LEFT", .6, .6, 60.0, 0.0, .8, "", normalizedDepth = .15,
            torsoInclinationDeg = 37.0)
        assertTrue(coaching.squat(points, 1000, 1000, descent, 100).joints.isEmpty())
        val excessive = descent.copy(torsoInclinationDeg = 70.0)
        assertEquals(PostureVisualState.WARNING,
            coaching.squat(points, 1000, 1000, excessive, 200).joints.single().state)
        assertEquals(11, coaching.squat(points, 1000, 1000, excessive, 460).joints.single().landmarkIndex)
    }

    @Test fun squatHeelLiftUsesStandingFootPitchAndClearsWhenOccluded() {
        val coaching = VisualCoaching()
        val points = MutableList(33) { point(0f, 0f, 0f) }.also {
            it[11] = point(.50f, .20f)
            it[23] = point(.50f, .50f)
            it[25] = point(.50f, .70f)
            it[27] = point(.50f, .90f)
            it[29] = point(.48f, .93f)
            it[31] = point(.58f, .95f)
        }
        val standing = SquatExerciseResult(true, SquatExercisePhase.STANDING, 0,
            "LEFT", .8, .8, 10.0, 0.0, .8, "", torsoInclinationDeg = 0.0)
        coaching.squat(points, 1000, 1000, standing, 100)
        val descent = standing.copy(phase = SquatExercisePhase.DESCENDING,
            normalizedDepth = .12, kneeFlexion = 55.0)
        assertTrue(coaching.squat(points, 1000, 1000, descent, 150).joints.isEmpty())
        points[29] = point(.48f, .88f)
        assertEquals(PostureVisualState.WARNING,
            coaching.squat(points, 1000, 1000, descent, 200).joints.single().state)
        val warning = coaching.squat(points, 1000, 1000, descent, 460).joints.single()
        assertEquals(29, warning.landmarkIndex)
        assertEquals(PostureVisualState.WRONG, warning.state)
        assertEquals(CorrectionDirection.DOWN, warning.direction)
        assertTrue(warning.target!!.y > points[29].y())
        points[31] = point(.58f, .95f, 0f)
        assertTrue(coaching.squat(points, 1000, 1000, descent, 500).joints.isEmpty())
    }

    @Test fun shallowSquatSelectsHipAndBodyRelativeDownTarget() {
        val coaching = VisualCoaching()
        val points = MutableList(33) { point(0f, 0f, 0f) }.also {
            it[11] = point(.50f, .15f)
            it[23] = point(.55f, .50f)
            it[25] = point(.65f, .67f)
            it[27] = point(.50f, .90f)
        }
        val result = SquatExerciseResult(true, SquatExercisePhase.DESCENDING, 0,
            "LEFT", .6, .6, 48.0, 0.0, .75, "", normalizedDepth = .14,
            torsoDeviationDeg = 5.0, shallowBottom = true, legLengthPx = 500.0)
        val warning = coaching.squat(points, 1000, 1000, result, 100)
        assertEquals(PostureVisualState.WARNING, warning.joints.single().state)
        val wrong = coaching.squat(points, 1000, 1000, result, 400)
        assertEquals(PostureVisualState.WRONG, wrong.joints.single().state)
        assertEquals(23, wrong.joints.single().landmarkIndex)
        assertEquals(CorrectionDirection.DOWN, wrong.joints.single().direction)
        assertTrue(wrong.joints.single().target!!.y > points[23].y())
        assertEquals(listOf(ConnectionCorrection(23, 25, PostureVisualState.WRONG)),
            wrong.connections)

        val reachedDepth = result.copy(normalizedDepth = .21, shallowBottom = false)
        val clearing = coaching.squat(points, 1000, 1000, reachedDepth, 450).joints.single()
        assertNull(clearing.target)
        assertNull(clearing.direction)
    }
}

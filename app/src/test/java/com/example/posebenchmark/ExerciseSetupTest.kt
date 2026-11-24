package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import java.util.Optional
import org.junit.Assert.*
import org.junit.Test

class ExerciseSetupTest {
    private fun point(x: Float, y: Float, visibility: Float = 1f) =
        NormalizedLandmark.create(x, y, 0f, Optional.of(visibility), Optional.of(1f))

    private fun squatPose(): MutableList<NormalizedLandmark> =
        MutableList(33) { point(0f, 0f, 0f) }.also {
            it[11] = point(.5f, .15f)
            it[23] = point(.5f, .45f)
            it[25] = point(.5f, .68f)
            it[27] = point(.5f, .90f)
        }

    private fun pushUpPose(): MutableList<NormalizedLandmark> =
        MutableList(33) { point(0f, 0f, 0f) }.also {
            it[11] = point(.20f, .40f)
            it[13] = point(.23f, .55f)
            it[15] = point(.22f, .72f)
            it[23] = point(.50f, .45f)
            it[27] = point(.80f, .50f)
        }

    @Test fun locksImmediatelyOnAnOffCenterSquatWithoutMatchingATemplate() {
        val controller = ExerciseSetupController()
        val pose = squatPose().also {
            it[11] = point(.05f, .70f)
            it[23] = point(.02f, .76f)
            it[25] = point(.08f, .78f)
            it[27] = point(.06f, .82f)
            it[12] = point(.15f, .70f)
            it[24] = point(.12f, .76f)
        }
        val setup = controller.update(ExerciseProfile.SQUAT, pose, 0)
        assertTrue(setup.placementLocked)
        assertTrue(setup.canScore)
        assertTrue(setup.missingParts.isEmpty())
    }

    @Test fun followsEitherSideAndNeverReopensTheGuideAfterLoss() {
        val controller = ExerciseSetupController()
        val pose = squatPose()
        assertTrue(controller.update(ExerciseProfile.SQUAT, pose, 0).canScore)
        assertFalse(controller.update(ExerciseProfile.SQUAT, null, 100).personLost)
        val lost = controller.update(ExerciseProfile.SQUAT, null, 650)
        assertTrue(lost.placementLocked)
        assertTrue(lost.personLost)
        assertFalse(lost.canScore)

        val right = MutableList(33) { point(0f, 0f, 0f) }
        for (i in listOf(11, 23, 25, 27)) {
            right[i + 1] = point(.9f, pose[i].y())
        }
        val recovered = controller.update(ExerciseProfile.SQUAT, right, 700)
        assertTrue(recovered.placementLocked)
        assertTrue(recovered.canScore)
        assertFalse(recovered.personLost)
        controller.reset()
        assertFalse(controller.update(ExerciseProfile.SQUAT, null, 750).placementLocked)
    }

    @Test fun partialPoseLocksTheGuideAndNamesPersistentMissingJoints() {
        val controller = ExerciseSetupController()
        val pose = squatPose().also { it[27] = point(.5f, 1.03f) }
        val partial = controller.update(ExerciseProfile.SQUAT, pose, 0)
        assertTrue(partial.placementLocked)
        assertFalse(partial.canScore)
        assertTrue(partial.missingParts.isEmpty())
        val obstructed = controller.update(ExerciseProfile.SQUAT, pose, 510)
        assertEquals(listOf(TrackingBodyPart.ANKLE), obstructed.missingParts)
        assertEquals("Show your ankle on one side", obstructed.trackingMessage())
        val recovered = controller.update(ExerciseProfile.SQUAT, squatPose(), 520)
        assertTrue(recovered.canScore)
        assertTrue(recovered.missingParts.isEmpty())
    }

    @Test fun pushUpAcceptsKneeWhenAnkleIsOutAndNamesAnObscuredHand() {
        val controller = ExerciseSetupController()
        val pose = pushUpPose().also {
            it[27] = point(1.10f, .5f)
            it[25] = point(.68f, .48f)
        }
        assertTrue(controller.update(ExerciseProfile.PUSH_UP, pose, 0).canScore)
        pose[15] = point(.22f, .72f, .1f)
        assertFalse(controller.update(ExerciseProfile.PUSH_UP, pose, 100).canScore)
        assertEquals(listOf(TrackingBodyPart.WRIST),
            controller.update(ExerciseProfile.PUSH_UP, pose, 650).missingParts)
    }
}

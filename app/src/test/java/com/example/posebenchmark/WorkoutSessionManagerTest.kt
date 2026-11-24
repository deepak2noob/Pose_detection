package com.example.posebenchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutSessionManagerTest {
    @Test fun workoutTrackingIncludesMissingPosesAndSkipsRestAndStaleFrames() {
        val session = WorkoutSessionManager(WorkoutExercise(ExerciseType.PUSH_UP, 2, 1))
        val camera = WorkoutCamera(front = false, width = 480, height = 640)
        val locked = SetupDisplay(placementLocked = true, canScore = true)
        session.start(1_000)
        session.recordTracking(1_050, 1_040, SetupDisplay(), camera)
        session.recordTracking(1_500, 1_480, locked, camera)
        session.recordTracking(3_100, 3_020, locked, camera)
        session.completedRep(3_100, PushUpRepMetrics(2_500, 3_100, 95.0))
        session.recordTracking(4_500, 4_480, locked, camera)
        session.startNextSet(5_000)
        session.recordTracking(5_100, 4_990, locked, camera)
        session.recordTracking(5_500, 5_470, locked, camera)
        session.completedRep(5_500, PushUpRepMetrics(5_050, 5_500, 100.0))

        val result = session.result().tracking!!
        assertEquals(500L, result.timeToLockMs)
        assertEquals(4, result.callbacks)
        assertEquals(3, result.callbacksWithRequiredJoints)
        assertEquals(2_600L, result.measurementMs)
        assertEquals(4.0 / 2.6, result.meanFps!!, .0001)
        assertEquals(1.0, result.medianFps!!, .0001)
        assertEquals(0, result.minimumIntervalFps)
        assertEquals(25.0, result.medianLatencyMs, .0001)
        assertEquals(80, result.p95LatencyMs)
        assertEquals(setOf(camera), result.cameras)
    }

    @Test fun pushUpSessionFinishesWithPushUpMetrics() {
        val session = WorkoutSessionManager(WorkoutExercise(ExerciseType.PUSH_UP, 1, 2))
        session.start(1_000)
        session.completedRep(2_000, PushUpRepMetrics(1_200, 2_000, 95.0))
        assertEquals(WorkoutSessionState.ACTIVE_SET, session.state)
        session.completedRep(3_100, PushUpRepMetrics(2_300, 3_100, 100.0))
        assertEquals(WorkoutSessionState.WORKOUT_COMPLETE, session.state)
        assertEquals(2, session.result().totalReps)
        assertEquals(95.0,
            (session.result().setResults[0].repResults[0].metrics as PushUpRepMetrics)
                .minimumElbowAngle, 0.001)
    }

    @Test fun countsSetsAndKeepsRealRepMetrics() {
        val session = WorkoutSessionManager(WorkoutExercise(ExerciseType.SQUAT, 3, 2))
        session.start(1_000)
        var time = 1_000L
        for (set in 1..3) {
            for (rep in 1..2) {
                time += 1_000
                val end = time
                session.recordSample(end - 100, rep * .2)
                session.completedRep(end, SquatRepMetrics(end - 900, end, 88.0 + rep,
                    .25 + rep * .01, descentDurationSeconds = .4,
                    ascentDurationSeconds = .5))
                assertEquals(rep, session.currentRep)
            }
            if (set < 3) {
                assertEquals(WorkoutSessionState.SET_COMPLETE, session.state)
                time += 500
                session.startNextSet(time)
                assertEquals(0, session.currentRep)
                assertEquals(set + 1, session.currentSet)
            }
        }
        assertEquals(WorkoutSessionState.WORKOUT_COMPLETE, session.state)
        val result = session.result()
        assertEquals(3, result.completedSets)
        assertEquals(6, result.totalReps)
        assertEquals(3, result.setResults.size)
        assertEquals(6, result.movementSamples.size)
        assertEquals(2, result.setResults[1].repResults[1].repNumber)
        assertTrue((result.setResults[1].repResults[1].metrics as SquatRepMetrics).maxKneeFlexion > 89.0)
    }
}

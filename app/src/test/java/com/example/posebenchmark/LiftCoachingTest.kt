package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.Landmark
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import java.util.Optional
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class LiftCoachingTest {
    @Test fun deadliftShowsRedForSustainedRoundingAndClearsWithoutAView() {
        val coach = DeadliftCoaching()
        val upright = deadliftPoints(.43f, .34f)
        val bent = deadliftPoints(.59f, .42f)
        for (time in listOf(0L, 150L, 300L, 450L)) {
            assertTrue(coach.analyze(upright, 1000, 1000, time,
                backMask(upright)).guidance.joints.isEmpty())
        }
        val straight = coach.analyze(bent, 1000, 1000, 525, backMask(bent))
        assertTrue(straight.guidance.joints.isEmpty())
        val rounded = backMask(bent, rounded = true)
        assertEquals(PostureVisualState.WARNING,
            coach.analyze(bent, 1000, 1000, 600, rounded).guidance.joints.single().state)
        val confirmed = coach.analyze(bent, 1000, 1000, 825, rounded)
        assertEquals(ConnectionCorrection(11, 23, PostureVisualState.WRONG),
            confirmed.guidance.connections.single())
        assertTrue(confirmed.message.contains("Set the weight down"))
        val lost = coach.analyze(bent, 1000, 1000, 900, null)
        assertTrue(lost.guidance.joints.isEmpty())
        assertNull(coach.analyze(upright, 1000, 1000, 975, backMask(upright)).completedRep)
    }

    @Test fun benchPressHighlightsTheFlaredElbowAndCountsAFullCycle() {
        val coach = BenchPressCoaching()
        val visible = List(33) { point(.5f, .5f) }
        val top = benchPoints(extended = true)
        val tucked = benchPoints()
        val flared = benchPoints(flared = true)
        coach.analyze(visible, top, 0)
        assertTrue(coach.analyze(visible, tucked, 100).guidance.joints.isEmpty())
        assertEquals(JointCorrection(13, PostureVisualState.WARNING),
            coach.analyze(visible, flared, 180).guidance.joints.single())
        assertEquals(JointCorrection(13, PostureVisualState.WRONG),
            coach.analyze(visible, flared, 405).guidance.joints.single())
        val finish = coach.analyze(visible, top, 550)
        assertTrue(finish.guidance.joints.isEmpty())
        assertEquals(.45, finish.completedRep!!.durationSeconds, .001)
        assertNull(coach.analyze(visible, top, 600).completedRep)
    }

    @Test fun benchPressSkipsFlareAndRepsWhenAnArmIsOccluded() {
        val coach = BenchPressCoaching()
        val visible = MutableList(33) { point(.5f, .5f) }
        val top = benchPoints(extended = true)
        coach.analyze(visible, top, 0)
        coach.analyze(visible, benchPoints(flared = true), 150)
        visible[16] = point(.5f, .5f, 0f)
        assertTrue(coach.analyze(visible, benchPoints(flared = true), 400).guidance.joints.isEmpty())
        visible[16] = point(.5f, .5f)
        assertNull(coach.analyze(visible, top, 450).completedRep)
    }

    private fun point(x: Float, y: Float, visibility: Float = 1f) =
        NormalizedLandmark.create(x, y, 0f, Optional.of(visibility), Optional.of(1f))

    private fun deadliftPoints(shoulderX: Float, shoulderY: Float) =
        MutableList(33) { point(0f, 0f, 0f) }.apply {
            this[0] = point(shoulderX + .07f, shoulderY - .08f)
            this[7] = point(shoulderX, shoulderY - .08f)
            this[11] = point(shoulderX, shoulderY)
            this[23] = point(.43f, .62f)
            this[25] = point(.52f, .75f)
            this[27] = point(.45f, .92f)
        }

    private fun backMask(points: List<NormalizedLandmark>, rounded: Boolean = false): (Double, Double) -> Boolean {
        val hip = points[23]
        val dx = (points[11].x() - hip.x()).toDouble()
        val dy = (points[11].y() - hip.y()).toDouble()
        val lengthSquared = dx * dx + dy * dy
        return { x, y ->
            val xOffset = x - hip.x()
            val yOffset = y - hip.y()
            val along = (xOffset * dx + yOffset * dy) / lengthSquared
            val back = (xOffset * dy - yOffset * dx) / lengthSquared
            val bow = if (rounded) .13 * (1 - abs(along - .5) / .3).coerceAtLeast(0.0) else 0.0
            along in 0.0..1.0 && back in -.12..(.12 + bow)
        }
    }

    private fun benchPoints(flared: Boolean = false, extended: Boolean = false) =
        MutableList(33) { Landmark.create(0f, 0f, 0f) }.apply {
            this[11] = Landmark.create(-.2f, 0f, 0f)
            this[12] = Landmark.create(.2f, 0f, 0f)
            this[23] = Landmark.create(-.14f, .4f, 0f)
            this[24] = Landmark.create(.14f, .4f, 0f)
            for (side in 0..1) {
                val direction = if (side == 0) -1 else 1
                val x = when {
                    extended -> direction * .2f
                    flared && side == 0 -> -.47f
                    else -> direction * .37f
                }
                val y = when {
                    extended -> 0f
                    flared && side == 0 -> .025f
                    else -> .16f
                }
                val z = if (extended) -.24f else 0f
                this[13 + side] = Landmark.create(x, y, z)
                this[15 + side] = Landmark.create(x, y, z - .24f)
            }
        }
}

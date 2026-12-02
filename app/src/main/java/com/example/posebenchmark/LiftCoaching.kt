package com.example.posebenchmark

import com.google.mediapipe.tasks.components.containers.Landmark
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

internal data class LiftFrame(
    val message: String,
    val guidance: PostureGuidance = PostureGuidance(),
    val completedRep: LiftRepMetrics? = null,
    val needsSetup: Boolean = false
)

/** Complete a cycle only after a sustained bottom and a return to the top. */
private class LiftCycle(private val startsAtTop: Boolean = false) {
    private var ready = false
    private var startTime: Long? = null
    private var bottomSince: Long? = null
    private var reachedBottom = false
    private var lastSample: Long? = null

    fun reset() {
        ready = false
        startTime = null
        bottomSince = null
        reachedBottom = false
        lastSample = null
    }

    fun update(bottom: Boolean, top: Boolean, now: Long): LiftRepMetrics? {
        val previous = lastSample
        if (previous != null && now - previous !in 1..350) reset()
        lastSample = now
        if (!top) {
            if (startsAtTop && !ready) return null
            if (startTime == null && (startsAtTop || bottom)) startTime = now
            if (bottom) {
                val firstBottom = bottomSince ?: now.also { bottomSince = it }
                if (now - firstBottom >= 65) reachedBottom = true
            } else {
                bottomSince = null
            }
            return null
        }
        ready = true
        val duration = startTime?.let { now - it }?.takeIf { reachedBottom && it in 250..15000 }
        startTime = null
        bottomSince = null
        reachedBottom = false
        return duration?.let { LiftRepMetrics(it / 1000.0) }
    }
}

/** A bad frame can show a warning, but only sustained evidence turns the overlay red. */
private class FormFault {
    private var began: Long? = null
    private var lastSample: Long? = null

    fun reset() {
        began = null
        lastSample = null
    }

    fun update(evidence: Boolean, now: Long): PostureVisualState? {
        if (!evidence) {
            reset()
            return null
        }
        val previous = lastSample
        if (previous == null || now - previous !in 1..350) began = now
        lastSample = now
        return if (now - (began ?: now) >= 200) PostureVisualState.WRONG else PostureVisualState.WARNING
    }
}

internal class DeadliftCoaching {
    companion object {
        const val SETUP = "Use a side view and start standing tall"
        private const val CALIBRATE_MS = 450
        // A sustained change in the side-view outline, relative to torso length.
        private const val ROUNDING_CHANGE = .045
    }

    private val cycle = LiftCycle()
    private val rounding = FormFault()
    private var calibrationSince: Long? = null
    private var calibrationTime: Long? = null
    private var calibrationSide: Int? = null
    private var calibrationCount = 0
    private var neutralOutline = 0.0
    private var facing = 0.0

    fun reset() {
        cycle.reset()
        rounding.reset()
        clearCalibration()
    }

    private fun clearCalibration() {
        calibrationSince = null
        calibrationTime = null
        calibrationSide = null
        calibrationCount = 0
        neutralOutline = 0.0
        facing = 0.0
    }

    fun analyze(
        points: List<NormalizedLandmark>,
        width: Int,
        height: Int,
        now: Long,
        personAt: ((Double, Double) -> Boolean)?
    ): LiftFrame {
        val side = calibrationSide ?: (0..1).maxBy { sideConfidence(points, it) }
        val confidence = sideConfidence(points, side)
        if (confidence < .60f || width <= 0 || height <= 0 || personAt == null) return viewLost(SETUP)
        val shoulder = points[11 + side]
        val hip = points[23 + side]
        val dx = (shoulder.x() - hip.x()).toDouble() * width
        val dy = (shoulder.y() - hip.y()).toDouble() * height
        val torsoLength = hypot(dx, dy)
        val otherShoulder = points.getOrNull(12 - side)
        val shoulderWidth = otherShoulder?.let { abs(it.x() - shoulder.x()) * width } ?: 0f
        if (torsoLength < 35 || (confidence(points, 12 - side) >= .60f &&
                shoulderWidth > torsoLength * .40) || dy >= 0) {
            return viewLost(SETUP)
        }

        val incline = Math.toDegrees(atan2(abs(dx), -dy))
        val top = incline < 15
        val bottom = incline >= 35 && dx * facing > 0
        val nose = points[0]
        val ear = points[7 + side]
        val faceOffset = (nose.x() - ear.x()).toDouble() * width
        val calibrationReady = calibrationCount >= 4 &&
            (calibrationTime ?: now) - (calibrationSince ?: now) >= CALIBRATE_MS
        if (!calibrationReady) {
            if (!top || confidence(points, 0) < .60f || abs(faceOffset) < torsoLength * .08) {
                return viewLost(SETUP)
            }
            val faceDirection = if (faceOffset > 0) 1.0 else -1.0
            val lastCalibration = calibrationTime
            if (lastCalibration != null && (now - lastCalibration !in 1..350 || facing != faceDirection)) {
                clearCalibration()
            }
            facing = faceDirection
        }
        val bow = measureBackBow(hip.x() * width.toDouble(), hip.y() * height.toDouble(),
            dx, dy, width, height, facing, personAt) ?: return viewLost("Keep your back outline in view")
        if (!calibrationReady) {
            if (calibrationSince == null) calibrationSince = now
            calibrationTime = now
            calibrationSide = side
            calibrationCount++
            neutralOutline += (bow - neutralOutline) / calibrationCount
            return LiftFrame("Stand tall briefly to set your starting posture", needsSetup = true)
        }

        val completed = cycle.update(bottom, top, now)
        val fault = rounding.update(incline >= 25 && dx * facing > 0 &&
            bow - neutralOutline >= ROUNDING_CHANGE, now)
        if (fault == null) {
            return LiftFrame("Brace your core and hinge at your hips", completedRep = completed)
        }
        val cue = VisualCue("deadlift_back", fault, 11 + side, listOf(11 + side to 23 + side),
            confidence = confidence, timestampMs = now)
        return LiftFrame("Back appears rounded. Set the weight down, then reset your brace and hip hinge.",
            postureGuidance(listOf(cue), null), completed)
    }

    private fun viewLost(message: String): LiftFrame {
        reset()
        return LiftFrame(message, needsSetup = true)
    }

    private fun sideConfidence(points: List<NormalizedLandmark>, side: Int) =
        minOf(confidence(points, 7 + side), confidence(points, 11 + side), confidence(points, 23 + side))
}

/**
 * Sample the back edge perpendicular to the hip–shoulder line. Mid-back protrusion is
 * measured against the chord of the sampled lower and upper edges, in torso lengths.
 */
internal fun measureBackBow(
    hipX: Double,
    hipY: Double,
    dx: Double,
    dy: Double,
    width: Int,
    height: Int,
    facing: Double,
    personAt: (Double, Double) -> Boolean
): Double? {
    val backX = dy * facing
    val backY = -dx * facing
    val positions = listOf(.20, .35, .50, .65, .80)
    val edges = positions.map { fraction ->
        val centerX = hipX + dx * fraction
        val centerY = hipY + dy * fraction
        fun inside(offset: Double): Boolean? {
            val x = (centerX + backX * offset) / width
            val y = (centerY + backY * offset) / height
            if (x !in 0.0..<1.0 || y !in 0.0..<1.0) return null
            return personAt(x, y)
        }
        if (inside(0.0) != true) return null
        (1..40).firstNotNullOfOrNull { step ->
            val offset = step * .01
            if (inside(offset) == false && inside(offset + .02) == false) offset else null
        } ?: return null
    }
    return (1..3).map { i ->
        edges[i] - (edges.first() + (edges.last() - edges.first()) * i / 4)
    }.sorted()[1]
}

internal class BenchPressCoaching {
    companion object {
        const val SETUP = "Frame both arms and hips from a raised angle at the foot of the bench"
        const val SAFETY = "Use a spotter and rack safeties. If you feel chest or shoulder pain, ask your spotter to help rack the weight and stop."
    }

    private val cycle = LiftCycle(startsAtTop = true)
    private val faults = List(2) { FormFault() }

    fun reset() {
        cycle.reset()
        faults.forEach { it.reset() }
    }

    fun analyze(points: List<NormalizedLandmark>, world: List<Landmark>, now: Long): LiftFrame {
        val required = listOf(11, 12, 13, 14, 15, 16, 23, 24)
        if (required.any { confidence(points, it) < .60f } || world.size <= 24) {
            reset()
            return LiftFrame(SETUP, needsSetup = true)
        }
        val shoulders = List(2) { world[11 + it].vector() }
        val hips = (world[23].vector() + world[24].vector()) * .5
        val armAcross = (shoulders[1] - shoulders[0]).unit()
        val down = hips - (shoulders[0] + shoulders[1]) * .5
        val torsoDown = (down - armAcross * down.dot(armAcross)).unit()
        val elbows = List(2) { world[13 + it].vector() }
        val forearms = List(2) { world[15 + it].vector() - elbows[it] }
        val upperArms = List(2) { elbows[it] - shoulders[it] }
        val bends = List(2) { angle(upperArms[it] * -1.0, forearms[it]) }
        if (!torsoDown.length.isFinite() || bends.any { !it.isFinite() }) {
            reset()
            return LiftFrame(SETUP, needsSetup = true)
        }

        val completed = cycle.update(bends.all { it <= 115 }, bends.all { it >= 155 }, now)
        val cues = (0..1).mapNotNull { side ->
            val arm = upperArms[side]
            val across = arm.dot(armAcross) * if (side == 0) -1 else 1
            val towardHips = arm.dot(torsoDown)
            val flare = Math.toDegrees(atan2(across, towardHips))
            val evidence = bends[side] <= 140 && across > .07 &&
                hypot(across, towardHips) >= arm.length * .55 && flare >= 78
            val fault = faults[side].update(evidence, now) ?: return@mapNotNull null
            val dx = points[23 + side].x() - points[11 + side].x()
            val dy = points[23 + side].y() - points[11 + side].y()
            val towardTorso = when {
                abs(dx) > abs(dy) ->
                    if (dx > 0f) CorrectionDirection.RIGHT else CorrectionDirection.LEFT
                dy > 0f -> CorrectionDirection.DOWN
                dy < 0f -> CorrectionDirection.UP
                else -> null
            }
            VisualCue("bench_elbow", fault, 13 + side, listOf(11 + side to 13 + side),
                direction = towardTorso.takeIf { evidence }, confidence = confidence(points, 13 + side), timestampMs = now)
        }
        val message = if (cues.isEmpty()) "Lower with control and keep your elbows slightly toward your sides"
            else "Elbows are flaring. On the next rep, bring them slightly toward your sides."
        return LiftFrame(message, postureGuidance(cues, null), completed)
    }
}

private fun confidence(points: List<NormalizedLandmark>, index: Int): Float {
    val point = points.getOrNull(index) ?: return 0f
    if (point.x() !in 0f..1f || point.y() !in 0f..1f) return 0f
    return point.visibility().orElse(0f).takeIf { it.isFinite() } ?: 0f
}

private data class Vector(val x: Double, val y: Double, val z: Double) {
    operator fun plus(other: Vector) = Vector(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vector) = Vector(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Double) = Vector(x * scale, y * scale, z * scale)
    fun dot(other: Vector) = x * other.x + y * other.y + z * other.z
    val length: Double get() = sqrt(dot(this))
    fun unit() = this * (1 / length)
}

private fun Landmark.vector() = Vector(x().toDouble(), y().toDouble(), z().toDouble())
private fun angle(a: Vector, b: Vector) = Math.toDegrees(acos(a.unit().dot(b.unit()).coerceIn(-1.0, 1.0)))

package com.example.posebenchmark

import java.util.TreeMap
import kotlin.math.ceil

data class WorkoutCamera(val front: Boolean, val width: Int, val height: Int)

data class WorkoutTrackingMetrics(
    val timeToLockMs: Long?,
    val callbacks: Int,
    val callbacksWithRequiredJoints: Int,
    val measurementMs: Long,
    val medianFps: Double?,
    val minimumIntervalFps: Int?,
    val medianLatencyMs: Double,
    val p95LatencyMs: Int,
    val cameras: Set<WorkoutCamera>
) {
    val meanFps: Double? get() = if (measurementMs > 0) callbacks * 1000.0 / measurementMs else null
}

/** Collects callbacks during active sets, including frames with no pose result. */
internal class WorkoutTrackingRecorder {
    private val latencies = TreeMap<Int, Int>()
    private val intervalCounts = TreeMap<Int, Int>()
    private val currentIntervals = mutableMapOf<Long, Int>()
    private val cameras = mutableSetOf<WorkoutCamera>()
    private var setStartMs = 0L
    private var lastCallbackMs = 0L
    private var measurementMs = 0L
    private var callbacks = 0
    private var callbacksWithRequiredJoints = 0
    private var timeToLockMs: Long? = null
    private var completeIntervals = 0

    fun startSet(timestampMs: Long) {
        setStartMs = timestampMs
        lastCallbackMs = timestampMs
    }

    fun record(sessionStartMs: Long, callbackMs: Long, submitMs: Long, setup: SetupDisplay,
               camera: WorkoutCamera) {
        if (submitMs < setStartMs || callbackMs < submitMs) return
        val latency = (callbackMs - submitMs).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        latencies[latency] = (latencies[latency] ?: 0) + 1
        val interval = (callbackMs - setStartMs) / 1000
        currentIntervals[interval] = (currentIntervals[interval] ?: 0) + 1
        lastCallbackMs = maxOf(lastCallbackMs, callbackMs)
        cameras += camera
        callbacks++
        if (setup.canScore) callbacksWithRequiredJoints++
        if (setup.placementLocked && timeToLockMs == null) timeToLockMs = callbackMs - sessionStartMs
    }

    fun finishSet() {
        val elapsed = lastCallbackMs - setStartMs
        measurementMs += elapsed
        val fullIntervals = (elapsed / 1000).toInt()
        var observedIntervals = 0
        for ((interval, count) in currentIntervals) {
            if (interval >= fullIntervals) continue
            intervalCounts[count] = (intervalCounts[count] ?: 0) + 1
            observedIntervals++
        }
        if (observedIntervals < fullIntervals) {
            intervalCounts[0] = (intervalCounts[0] ?: 0) + fullIntervals - observedIntervals
        }
        completeIntervals += fullIntervals
        currentIntervals.clear()
    }

    fun result(): WorkoutTrackingMetrics? {
        if (callbacks == 0) return null
        return WorkoutTrackingMetrics(timeToLockMs, callbacks, callbacksWithRequiredJoints,
            measurementMs,
            intervalCounts.median(completeIntervals).takeIf { completeIntervals > 0 },
            intervalCounts.firstEntry()?.key,
            latencies.median(callbacks),
            latencies.atRank(ceil(callbacks * .95).toInt()),
            cameras.toSet())
    }

    private fun Map<Int, Int>.median(count: Int): Double =
        if (count == 0) Double.NaN else (atRank((count + 1) / 2).toDouble() + atRank(count / 2 + 1)) / 2

    private fun Map<Int, Int>.atRank(rank: Int): Int {
        var remaining = rank
        for ((value, count) in this) {
            remaining -= count
            if (remaining <= 0) return value
        }
        error("Sample rank exceeds the number of recorded values")
    }
}

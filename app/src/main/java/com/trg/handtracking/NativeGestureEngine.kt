package com.trg.handtracking
object NativeGestureEngine {
    private val loaded: Boolean = try { System.loadLibrary("gesture_engine"); true } catch (_: UnsatisfiedLinkError) { false }
    external fun classify(points: FloatArray): String
    fun recognise(points: FloatArray): String = if (loaded && points.size == 63) classify(points) else "Tracking"
}

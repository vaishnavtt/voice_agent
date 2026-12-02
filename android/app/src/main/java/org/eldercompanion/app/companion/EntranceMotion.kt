package org.eldercompanion.app.companion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal const val WALK_MILLIS = 2540L
internal const val ENTRANCE_MILLIS = 3700L

internal class EntranceSession {
    var elapsed by mutableLongStateOf(0L)
        private set
    val finished get() = elapsed == ENTRANCE_MILLIS

    fun moveTo(milliseconds: Long) {
        elapsed = milliseconds.coerceIn(elapsed, ENTRANCE_MILLIS)
    }

    fun finish() = moveTo(ENTRANCE_MILLIS)
}

internal enum class ArrivalPhase { ENTERING, GREETING, ARRIVED }

internal data class ArrivalPose(
    val phase: ArrivalPhase,
    val approach: Float,
    val stride: Float = 0f,
    val leftLift: Float = 0f,
    val rightLift: Float = 0f,
    val bob: Float = 0f,
    val greeting: Float = 0f,
    val greetingElbow: Float = 0f,
    val wrist: Float = 0f,
)

internal fun arrivalAt(elapsed: Long): ArrivalPose {
    if (elapsed >= ENTRANCE_MILLIS) return ArrivalPose(ArrivalPhase.ARRIVED, 1f)
    if (elapsed < WALK_MILLIS) {
        val time = (elapsed / WALK_MILLIS.toFloat()).coerceIn(0f, 1f)
        val step = time * (4.6 * PI)
        val weight = smoothStep(time / .13f) * (1f - smoothStep((time - .74f) / .26f))
        val lift = sin(step).toFloat() * weight
        return ArrivalPose(
            ArrivalPhase.ENTERING,
            smoothStep(time),
            cos(step).toFloat() * weight,
            lift.coerceAtLeast(0f),
            (-lift).coerceAtLeast(0f),
            -12f * lift * lift,
        )
    }
    val time = (elapsed - WALK_MILLIS) / (ENTRANCE_MILLIS - WALK_MILLIS).toFloat()
    val lift = smoothStep(time / .22f) * (1f - smoothStep((time - .76f) / .24f))
    // Bend the elbow before raising the shoulder so the hand travels up rather than sweeping wide.
    val shoulder = smoothStep((lift - .38f) / .62f)
    return ArrivalPose(
        ArrivalPhase.GREETING, 1f, greeting = shoulder,
        greetingElbow = -105f * smoothStep(lift / .38f),
        wrist = (sin(time * 6 * PI).toFloat() * 22f) * shoulder,
    )
}

private fun smoothStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

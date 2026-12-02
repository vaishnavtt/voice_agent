package org.eldercompanion.app.companion

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.atan2
import org.eldercompanion.app.ActivityState
import org.eldercompanion.app.R
import org.eldercompanion.app.speech.Mouth

@Composable
internal fun Avatar(
    state: ActivityState,
    mouth: Mouth,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    entrance: EntranceSession? = null,
    previewMillis: Long? = null,
) {
    val artwork = ImageBitmap.imageResource(R.drawable.companion_full_body)
    val rig = remember(artwork) { CharacterRig(artwork) }
    LaunchedEffect(entrance, reducedMotion, state) {
        val session = entrance ?: return@LaunchedEffect
        if (reducedMotion || state != ActivityState.IDLE) session.finish()
        if (session.finished) return@LaunchedEffect
        val initial = session.elapsed
        val start = withFrameNanos { it }
        while (!session.finished) {
            withFrameNanos { session.moveTo(initial + (it - start) / 1_000_000L) }
        }
    }
    val motion = if (reducedMotion || previewMillis != null) null else rememberMotion()
    Canvas(modifier.clip(RoundedCornerShape(26.dp))) {
        val arrival = arrivalAt(if (reducedMotion) ENTRANCE_MILLIS else
            previewMillis ?: entrance?.elapsed ?: ENTRANCE_MILLIS)
        val breathing = if (reducedMotion || previewMillis != null) 0f else motion?.breath?.value ?: 0f
        val blink = if (reducedMotion || previewMillis != null) 0f else motion?.blink?.value ?: 0f
        drawStage()
        drawCharacter(rig, arrival, state, mouth, reducedMotion, breathing, blink)
    }
}

private data class IdleMotion(
    val breath: androidx.compose.runtime.State<Float>,
    val blink: androidx.compose.runtime.State<Float>,
)

@Composable
private fun rememberMotion(): IdleMotion {
    val life = rememberInfiniteTransition(label = "Companion posture")
    val breathing = life.animateFloat(-1f, 1f, infiniteRepeatable(tween(2300), RepeatMode.Reverse),
        label = "Breathing")
    val blink = life.animateFloat(0f, 0f, infiniteRepeatable(keyframes {
        durationMillis = 4900
        0f at 4430
        1f at 4510
        0f at 4640
    }), label = "Blink")
    return IdleMotion(breathing, blink)
}

private fun DrawScope.drawStage() {
    val w = size.width
    val h = size.height
    drawRect(Brush.verticalGradient(listOf(Color(0xFFF8F2E5), Color(0xFFE0E7D8))))
    val horizon = h * .43f
    drawRect(Brush.verticalGradient(listOf(Color(0xFFDFE6D8), Color(0xFFEFE6D6)), horizon, h),
        topLeft = Offset(0f, horizon), size = Size(w, h - horizon))
    for (i in -2..2) {
        drawLine(Color(0xFFF9F2E7).copy(alpha = .55f),
            Offset(w * (.5f + i * .038f), horizon), Offset(w * (.5f + i * .36f), h),
            strokeWidth = (h * .003f).coerceAtLeast(1f))
    }
}

private fun DrawScope.drawCharacter(
    rig: CharacterRig, arrival: ArrivalPose, state: ActivityState, mouth: Mouth,
    reduced: Boolean, breath: Float, blink: Float,
) {
    val approach = arrival.approach
    val scale = minOf(size.height * .89f / 1524f, size.width / 1250f) * (.50f + .50f * approach)
    val centerX = size.width * (.455f + .045f * approach)
    val groundY = size.height * (.61f + .345f * approach)
    val shadowWidth = 440f * scale
    val shadowHeight = 34f * scale
    for (ring in 3 downTo 1) {
        val spread = .50f + ring * .30f
        drawOval(Color(0xFF53422D).copy(alpha = if (ring == 1) .14f else .058f),
            topLeft = Offset(centerX - shadowWidth * spread / 2, groundY - shadowHeight * spread / 2),
            size = Size(shadowWidth * spread, shadowHeight * spread))
    }

    withTransform({
        translate(centerX, groundY)
        scale(scale, scale, Offset.Zero)
        translate(-500f, -1524f)
    }) {
        val settled = arrival.phase == ArrivalPhase.ARRIVED
        val bob = if (settled && !reduced) breath * 3f else arrival.bob
        val sway = if (settled && !reduced) breath * 3f else arrival.stride * 8f
        rig.leg(this, rig.leftLeg, arrival.leftLift, arrival.stride, bob, sway)
        rig.leg(this, rig.rightLeg, arrival.rightLift, -arrival.stride, bob, sway)
        translateBody(sway, bob) {
            val gesture = if (settled && state == ActivityState.SPEAKING && !reduced) breath * 5f + 4f else 0f
            rig.arm(this, rig.leftArm, -19f - arrival.stride * 14f, 0f, 0f)
            val greet = arrival.greeting
            rig.arm(this, rig.rightArm, 19f - arrival.stride * 14f - greet * 78f - gesture,
                arrival.greetingElbow - gesture, arrival.wrist)
            rig.render(this, rig.torso)
            val tilt = if (reduced) 0f else when (state) {
                ActivityState.LISTENING -> -4f + breath
                ActivityState.THINKING, ActivityState.SYNTHESIZING -> 3f + breath
                ActivityState.ERROR -> -2f
                else -> arrival.stride * 2f + breath * .8f
            }
            withTransform({ rotate(tilt, Offset(501f, 249f)) }) {
                rig.render(this, rig.head)
                if (blink > .05f) {
                    eyelid(464f, blink)
                    eyelid(540f, blink * .96f)
                } else if (!reduced && state == ActivityState.LISTENING) {
                    for (x in listOf(464f, 540f)) {
                        drawCircle(Color(0xFF331D17), 4.3f, Offset(x + breath * 1.7f, 140f))
                        drawCircle(Color(0xFFE5CEB4), 1.1f, Offset(x + breath * 1.7f - 1f, 139f))
                    }
                }
                if (state == ActivityState.SPEAKING && mouth.opening > .05f) drawMouth(mouth)
            }
        }
    }
}

private inline fun DrawScope.translateBody(x: Float, y: Float, crossinline block: DrawScope.() -> Unit) =
    withTransform({ translate(x, y) }) { block() }

private fun DrawScope.eyelid(x: Float, closure: Float) {
    val y = 140f
    val patch = Path().apply {
        moveTo(x - 26, y + 2)
        quadraticTo(x, y - 21, x + 26, y + 2)
        quadraticTo(x, y - 21 + 39f * closure, x - 26, y + 2)
        close()
    }
    drawPath(patch, Brush.verticalGradient(listOf(Color(0xFFAD7355), Color(0xFFC99774)), y - 12, y + 15))
    if (closure > .75f) {
        val line = Path().apply {
            moveTo(x - 24, y + 2)
            quadraticTo(x, y + 13, x + 24, y + 2)
        }
        drawPath(line, Color(0xFF6F4434), style = Stroke(2.5f))
    }
}

private fun DrawScope.drawMouth(shape: Mouth) {
    val x = 500f
    val top = 207f
    val half = 38f - shape.roundness * 14f
    val opening = 5f + shape.opening * 20f
    val lips = Path().apply {
        moveTo(x - half, top + 3f)
        cubicTo(x - half * .5f, top - 4f, x + half * .5f, top - 4f, x + half, top + 3f)
        cubicTo(x + half * .69f, top + opening, x - half * .69f, top + opening, x - half, top + 3f)
        close()
    }
    drawPath(lips, Brush.verticalGradient(listOf(Color(0xFF422524), Color(0xFF783F38)), top, top + opening))
    drawPath(lips, Color(0xFFA86B57), style = Stroke(3f))
}

private class CharacterRig(private val artwork: ImageBitmap) {
    val head = part(370,0, 618,0, 622,242, 550,272, 499,298, 433,270, 374,242)
    val torso = part(420,245, 565,245, 689,307, 664,402, 647,470,
        670,721, 679,813, 322,813, 319,730, 346,461, 324,376, 310,324)
    val leftLeg = Leg(
        Offset(410f, 790f), Offset(396f, 1090f), Offset(382f, 1430f),
        part(316,749, 506,752, 494,844, 473,1005, 460,1130, 328,1138, 321,971),
        part(326,1050, 461,1050, 457,1283, 435,1441, 327,1441, 316,1310),
        part(317,1405, 441,1405, 442,1533, 300,1533),
    )
    val rightLeg = Leg(
        Offset(586f, 790f), Offset(594f, 1090f), Offset(602f, 1430f),
        part(496,749, 666,750, 674,974, 656,1137, 525,1130, 510,953, 490,841),
        part(525,1050, 660,1050, 670,1340, 665,1442, 543,1442, 529,1280),
        part(539,1404, 667,1404, 690,1533, 541,1533),
    )
    val leftArm = Arm(
        Offset(326f, 370f), Offset(234f, 546f), Offset(128f, 720f),
        part(303,313, 359,326, 362,410, 342,489, 281,599, 174,565, 217,477),
        part(181,496, 292,537, 256,631, 168,748, 96,744, 91,675),
        part(98,699, 162,733, 147,873, 34,889, 39,778),
    )
    val rightArm = Arm(
        Offset(671f, 370f), Offset(756f, 546f), Offset(871f, 727f),
        part(640,321, 697,311, 760,429, 804,552, 712,596, 655,485, 637,405),
        part(714,527, 792,507, 897,660, 905,742, 841,755, 754,653),
        part(842,735, 908,699, 970,777, 973,891, 871,880),
    )

    fun render(scope: DrawScope, layer: Path) = with(scope) { clipPath(layer) { drawImage(artwork) } }

    fun leg(scope: DrawScope, leg: Leg, lift: Float, stride: Float, bob: Float, sway: Float) = with(scope) {
        val hip = leg.hip + Offset(sway, bob)
        val knee = leg.knee + Offset(stride * 29f, -lift * 30f + bob * .35f)
        val ankle = leg.ankle + Offset(stride * 32f, -lift * 66f)
        withTransform({
            translate(ankle.x - leg.ankle.x, ankle.y - leg.ankle.y)
            rotate(lift * stride * 11f, leg.ankle)
        }) { render(this, leg.shoe) }
        link(leg.knee, leg.ankle, knee, ankle) { render(this, leg.lower) }
        link(leg.hip, leg.knee, hip, knee) { render(this, leg.upper) }
    }

    fun arm(scope: DrawScope, arm: Arm, shoulder: Float, elbow: Float, wrist: Float) = with(scope) {
        withTransform({ rotate(shoulder, arm.shoulder) }) {
            withTransform({ rotate(elbow, arm.elbow) }) {
                withTransform({ rotate(wrist, arm.wrist) }) { render(this, arm.hand) }
                render(this, arm.forearm)
            }
            render(this, arm.upper)
        }
    }

    data class Leg(val hip: Offset, val knee: Offset, val ankle: Offset,
                   val upper: Path, val lower: Path, val shoe: Path)
    data class Arm(val shoulder: Offset, val elbow: Offset, val wrist: Offset,
                   val upper: Path, val forearm: Path, val hand: Path)
}

private fun part(vararg coords: Int): Path = Path().apply {
    moveTo(coords[0].toFloat(), coords[1].toFloat())
    for (index in 2 until coords.size step 2) lineTo(coords[index].toFloat(), coords[index + 1].toFloat())
    close()
}

private fun DrawScope.link(
    start: Offset, end: Offset, targetStart: Offset, targetEnd: Offset,
    draw: DrawScope.() -> Unit,
) {
    val original = end - start
    val target = targetEnd - targetStart
    fun angle(offset: Offset) = atan2(offset.y, offset.x) * (180f / PI.toFloat())
    withTransform({
        translate(targetStart.x, targetStart.y)
        rotate(angle(target), Offset.Zero)
        scale(target.getDistance() / original.getDistance(), 1f, Offset.Zero)
        rotate(-angle(original), Offset.Zero)
        translate(-start.x, -start.y)
    }) { draw() }
}

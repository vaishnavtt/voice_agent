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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.eldercompanion.app.ActivityState
import org.eldercompanion.app.R
import org.eldercompanion.app.speech.Mouth

@Composable
internal fun Avatar(state: ActivityState, mouth: Mouth, reducedMotion: Boolean, modifier: Modifier = Modifier) {
    val portrait = ImageBitmap.imageResource(R.drawable.companion_portrait)
    var breathing = 0f
    var blink = 0f
    if (!reducedMotion) {
        val life = rememberInfiniteTransition(label = "Portrait movement")
        val breathPosition by life.animateFloat(
            0f, 1f, infiniteRepeatable(tween(2200), RepeatMode.Reverse), label = "Breathing",
        )
        val blinkPosition by life.animateFloat(
            0f, 0f, infiniteRepeatable(keyframes {
                durationMillis = 4300
                0f at 3890
                1f at 3990
                0f at 4110
            }), label = "Blink",
        )
        breathing = breathPosition
        blink = blinkPosition
    }
    Canvas(modifier.clip(RoundedCornerShape(26.dp))) {
        drawRect(Brush.verticalGradient(listOf(Color(0xFFE7EFE4), Color(0xFFC6DED0))))
        val tilt = when (state) {
            ActivityState.LISTENING -> -1.6f
            ActivityState.THINKING, ActivityState.SYNTHESIZING -> 1.3f
            ActivityState.ERROR -> -.7f
            else -> 0f
        }
        withTransform({
            translate(0f, if (reducedMotion) 0f else -breathing * size.height * .008f)
            rotate(if (reducedMotion) 0f else tilt * (.55f + breathing * .45f), center)
            scale(1f + breathing * .009f, 1f + breathing * .012f, center)
        }) {
            drawImage(portrait, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
            if (blink > .05f) {
                eyelid(.424f, blink)
                eyelid(.568f, (blink * .97f).coerceAtMost(1f))
            }
            if (state == ActivityState.SPEAKING && mouth.opening > .05f) drawMouth(mouth)
        }
    }
}

private fun DrawScope.eyelid(centerX: Float, closure: Float) {
    val x = centerX * size.width
    val y = .289f * size.height
    val halfWidth = .039f * size.width
    val arch = .019f * size.height
    val lid = Path().apply {
        moveTo(x - halfWidth, y)
        quadraticTo(x, y - arch, x + halfWidth, y)
        quadraticTo(x, y - arch + (.032f * closure * size.height), x - halfWidth, y)
        close()
    }
    drawPath(lid, Brush.verticalGradient(listOf(Color(0xFFA06447), Color(0xFFB97855)), y - arch, y + arch))
    if (closure > .75f) {
        val crease = Path().apply {
            moveTo(x - halfWidth, y)
            quadraticTo(x, y + arch * .55f, x + halfWidth, y)
        }
        drawPath(crease, Color(0xFF713B2B), style = Stroke(size.width * .0026f))
    }
}

private fun DrawScope.drawMouth(shape: Mouth) {
    val x = .496f * size.width
    val top = .423f * size.height
    val width = size.width * (.056f - shape.roundness * .021f)
    val opening = size.height * (.006f + shape.opening * .031f)
    val lips = Path().apply {
        moveTo(x - width, top + opening * .1f)
        cubicTo(x - width * .60f, top - opening * .24f, x + width * .60f,
            top - opening * .24f, x + width, top + opening * .1f)
        cubicTo(x + width * .58f, top + opening, x - width * .58f,
            top + opening, x - width, top + opening * .1f)
        close()
    }
    drawPath(lips, Brush.verticalGradient(listOf(Color(0xFF402221), Color(0xFF6F3735)), top, top + opening))
    drawPath(lips, Color(0xFFAD6858), style = Stroke(size.width * .0045f))
}

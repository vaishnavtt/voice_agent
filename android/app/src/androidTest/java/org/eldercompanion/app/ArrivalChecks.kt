package org.eldercompanion.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.eldercompanion.app.companion.Avatar
import org.eldercompanion.app.companion.ENTRANCE_MILLIS
import org.eldercompanion.app.speech.Mouth
import org.eldercompanion.app.speech.Playback

internal fun captureArrival(instrumentation: Instrumentation): String = with(instrumentation) {
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val output = File(targetContext.cacheDir, "arrival-evidence").apply { mkdirs() }
    var time by mutableLongStateOf(0L)
    var state by mutableStateOf(ActivityState.IDLE)
    var mouth by mutableStateOf(Mouth.Closed)
    var stillMouth by mutableStateOf<Mouth?>(null)
    var reduced by mutableStateOf(false)
    var sampling by mutableStateOf(true)
    try {
        runOnMainSync {
            val model = ViewModelProvider(activity)[CompanionModel::class.java]
            model.entrance.finish()
            model.inConversation = true
            model.inConversation = false
            model.locale = "ml-IN"
            check(model.entrance.finished)
            activity.setContent {
                Avatar(state, stillMouth ?: mouth, reduced, Modifier.fillMaxSize(),
                    previewMillis = time.takeIf { sampling })
            }
        }
        fun capture(name: String) {
            waitForIdleSync()
            val bitmap = softwareFrame(activity)
            try {
                File(output, "$name.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally {
                bitmap.recycle()
            }
        }

        for ((name, elapsed) in listOf("01-distant" to 0L, "02-walk" to 1390L,
                "03-arrived" to ENTRANCE_MILLIS, "04-greeting" to 3010L)) {
            runOnMainSync { time = elapsed }
            Thread.sleep(70)
            capture(name)
        }
        runOnMainSync { time = 0L; reduced = true }
        Thread.sleep(70)
        capture("06-reduced-motion")
        runOnMainSync { reduced = false; time = ENTRANCE_MILLIS; state = ActivityState.LISTENING }
        Thread.sleep(70)
        capture("07-listening")
        runOnMainSync { state = ActivityState.THINKING }
        Thread.sleep(70)
        capture("08-thinking")

        val audible = CompletableDeferred<Mouth>()
        val playback = scope.launch {
            try {
                val speech = Api().synthesize(fixtureToken(), "Fixture context entries: 1", "ml-IN")
                state = ActivityState.SPEAKING
                Playback(targetContext).play(speech, { shape ->
                    mouth = shape
                    if (shape.opening > .3f) audible.complete(shape)
                }, { audible.completeExceptionally(IllegalStateException("Audio focus lost")) })
            } catch (error: Exception) {
                audible.completeExceptionally(error)
                throw error
            } finally {
                state = ActivityState.IDLE
                mouth = Mouth.Closed
            }
        }
        val openMouth = runBlocking { withTimeout(10_000L) { audible.await() } }
        runOnMainSync { stillMouth = openMouth }
        Thread.sleep(38)
        capture("05-speaking")
        runOnMainSync { stillMouth = null }
        for (frame in 0..10) {
            Thread.sleep(70)
            capture("speaking-" + frame.toString().padStart(2, '0'))
        }
        playback.cancel()
        runBlocking { playback.join() }
        runOnMainSync { check(mouth == Mouth.Closed) }

        // Sample the real Compose renderer into an animation preview even on the headless ATD.
        for (frame in 0..31) {
            runOnMainSync { time = (frame * 120L).coerceAtMost(ENTRANCE_MILLIS) }
            Thread.sleep(38)
            capture("entrance-" + frame.toString().padStart(2, '0'))
        }
        fun checkIdleMotion(reducedMotion: Boolean) {
            runOnMainSync { sampling = false; reduced = reducedMotion }
            Thread.sleep(250)
            val before = softwareFrame(activity)
            Thread.sleep(780)
            val after = softwareFrame(activity)
            try {
                check(before.sameAs(after) == reducedMotion) { "Unexpected idle animation with reducedMotion=$reducedMotion" }
            } finally {
                before.recycle()
                after.recycle()
            }
        }
        checkIdleMotion(reducedMotion = false)
        checkIdleMotion(reducedMotion = true)
        "Captured entrance, greeting, activity states and AudioTrack-driven speaking frames. Idle and reduced motion passed."
    } finally {
        scope.cancel()
        runOnMainSync { activity.finish() }
    }
}

private fun Instrumentation.softwareFrame(activity: MainActivity): Bitmap {
    lateinit var bitmap: Bitmap
    runOnMainSync {
        val view = activity.window.decorView
        check(view.width > 0 && view.height > 0)
        bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
    }
    return bitmap
}

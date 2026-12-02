package org.eldercompanion.app.handwriting

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class InkPoint(val x: Float, val y: Float, val t: Long)
internal data class InkStrokeData(val points: List<InkPoint>)

internal sealed class HandwritingResult {
    data class Success(val candidates: List<String>) : HandwritingResult()
    data class Failure(val message: String) : HandwritingResult()
}

internal class HandwritingRecognizer {
    private val modelManager = RemoteModelManager.getInstance()

    fun languageTagForLocale(locale: String): String =
        if (locale.startsWith("ml")) "ml" else "en"

    private fun buildModel(languageTag: String): DigitalInkRecognitionModel? {
        val identifier = DigitalInkRecognitionModelIdentifier.fromLanguageTag(languageTag) ?: return null
        return DigitalInkRecognitionModel.builder(identifier).build()
    }

    suspend fun isModelDownloaded(languageTag: String): Boolean {
        val model = buildModel(languageTag) ?: return false
        return suspendCancellableCoroutine { cont ->
            modelManager.isModelDownloaded(model)
                .addOnSuccessListener { downloaded -> cont.resume(downloaded) }
                .addOnFailureListener { cont.resume(false) }
        }
    }

    suspend fun downloadModel(languageTag: String): Boolean {
        val model = buildModel(languageTag) ?: return false
        return suspendCancellableCoroutine { cont ->
            modelManager.download(model, DownloadConditions.Builder().build())
                .addOnSuccessListener { cont.resume(true) }
                .addOnFailureListener { cont.resume(false) }
        }
    }

    suspend fun recognize(strokes: List<InkStrokeData>, languageTag: String): HandwritingResult {
        if (strokes.isEmpty()) {
            return HandwritingResult.Failure("Write something on the pad first.")
        }
        val model = buildModel(languageTag)
            ?: return HandwritingResult.Failure("Language model is not supported.")
        if (!isModelDownloaded(languageTag)) {
            return HandwritingResult.Failure("Language model is not downloaded yet.")
        }

        val inkBuilder = Ink.builder()
        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            val strokeBuilder = Ink.Stroke.builder()
            for (pt in stroke.points) {
                strokeBuilder.addPoint(Ink.Point.create(pt.x, pt.y, pt.t))
            }
            inkBuilder.addStroke(strokeBuilder.build())
        }
        val ink = inkBuilder.build()

        val recognizer = DigitalInkRecognition.getClient(
            DigitalInkRecognizerOptions.builder(model).build(),
        )
        return try {
            val candidates = suspendCancellableCoroutine<List<String>> { cont ->
                recognizer.recognize(ink)
                    .addOnSuccessListener { result ->
                        cont.resume(result.candidates.map { it.text }.filter { it.isNotBlank() }.distinct().take(6))
                    }
                    .addOnFailureListener { exc -> cont.resumeWithException(exc) }
            }
            if (candidates.isEmpty()) {
                HandwritingResult.Failure("No text recognized. Try writing more clearly or edit below.")
            } else {
                HandwritingResult.Success(candidates)
            }
        } catch (_: Exception) {
            HandwritingResult.Failure("Handwriting recognition failed. You can still type or edit below.")
        } finally {
            recognizer.close()
        }
    }
}

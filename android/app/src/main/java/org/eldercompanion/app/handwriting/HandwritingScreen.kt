package org.eldercompanion.app.handwriting

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.eldercompanion.app.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandwritingScreen(
    locale: String,
    onLocaleChange: (String) -> Unit,
    label: (Int) -> String,
    onBack: () -> Unit,
    onSendToConversation: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val recognizer = remember { HandwritingRecognizer() }
    val scope = rememberCoroutineScope()
    val strokes = remember { mutableStateListOf<InkStrokeData>() }
    val currentPoints = remember { mutableStateListOf<InkPoint>() }

    val tag = recognizer.languageTagForLocale(locale)
    var modelReady by remember(tag) { mutableStateOf<Boolean?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var recognizing by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<String>>(emptyList()) }
    var recognizedText by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(tag) {
        modelReady = recognizer.isModelDownloaded(tag)
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(onBack, Modifier.heightIn(min = 52.dp)) {
            Text(label(R.string.home))
        }
        Text(
            label(R.string.write),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(label(R.string.handwriting_offline_note), style = MaterialTheme.typography.bodyMedium)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((code, name) in listOf("en-IN" to R.string.english, "ml-IN" to R.string.malayalam)) {
                FilterChip(
                    selected = locale == code,
                    onClick = { onLocaleChange(code) },
                    label = { Text(label(name)) },
                    modifier = Modifier.heightIn(min = 52.dp),
                )
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val modelStatusText = when (modelReady) {
                    true -> label(R.string.handwriting_model_ready)
                    false -> label(R.string.handwriting_model_missing)
                    null -> label(R.string.handwriting_model_checking)
                }
                Text(
                    modelStatusText,
                    Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (modelReady == false) {
                    Button(
                        onClick = {
                            if (downloading) return@Button
                            downloading = true
                            statusMessage = null
                            scope.launch {
                                val ok = recognizer.downloadModel(tag)
                                modelReady = recognizer.isModelDownloaded(tag)
                                downloading = false
                                statusMessage = if (ok) {
                                    label(R.string.handwriting_model_ready)
                                } else {
                                    label(R.string.handwriting_download_failed)
                                }
                            }
                        },
                        enabled = !downloading,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (downloading) label(R.string.downloading) else label(R.string.download_model))
                    }
                }
            }
        }

        val canvasDesc = label(R.string.handwriting_canvas_desc)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(Color.White, MaterialTheme.shapes.medium)
                .border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                .semantics { contentDescription = canvasDesc }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            currentPoints.clear()
                            currentPoints.add(InkPoint(offset.x, offset.y, System.currentTimeMillis()))
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            currentPoints.add(
                                InkPoint(change.position.x, change.position.y, System.currentTimeMillis()),
                            )
                        },
                        onDragEnd = {
                            if (currentPoints.isNotEmpty()) {
                                strokes.add(InkStrokeData(currentPoints.toList()))
                                currentPoints.clear()
                            }
                        },
                        onDragCancel = {
                            currentPoints.clear()
                        },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val strokeStyle = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val inkColor = Color(0xFF175C48)
                for (stroke in strokes) {
                    if (stroke.points.isEmpty()) continue
                    val path = Path().apply {
                        moveTo(stroke.points.first().x, stroke.points.first().y)
                        for (pt in stroke.points.drop(1)) {
                            lineTo(pt.x, pt.y)
                        }
                    }
                    drawPath(path, inkColor, style = strokeStyle)
                }
                if (currentPoints.isNotEmpty()) {
                    val path = Path().apply {
                        moveTo(currentPoints.first().x, currentPoints.first().y)
                        for (pt in currentPoints.drop(1)) {
                            lineTo(pt.x, pt.y)
                        }
                    }
                    drawPath(path, inkColor, style = strokeStyle)
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
                },
                enabled = strokes.isNotEmpty(),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Text(label(R.string.undo))
            }
            OutlinedButton(
                onClick = {
                    strokes.clear()
                    currentPoints.clear()
                    candidates = emptyList()
                    statusMessage = null
                },
                enabled = strokes.isNotEmpty() || candidates.isNotEmpty(),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Text(label(R.string.clear))
            }
            Button(
                onClick = {
                    if (recognizing) return@Button
                    recognizing = true
                    statusMessage = null
                    scope.launch {
                        when (val result = recognizer.recognize(strokes.toList(), tag)) {
                            is HandwritingResult.Success -> {
                                candidates = result.candidates
                                if (recognizedText.isBlank()) {
                                    recognizedText = result.candidates.first()
                                }
                            }
                            is HandwritingResult.Failure -> {
                                statusMessage = result.message
                            }
                        }
                        recognizing = false
                    }
                },
                enabled = strokes.isNotEmpty() && !recognizing,
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Text(if (recognizing) label(R.string.recognizing) else label(R.string.recognize))
            }
        }

        if (statusMessage != null) {
            Text(
                statusMessage.orEmpty(),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (candidates.isNotEmpty()) {
            Text(label(R.string.handwriting_candidates), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (candidate in candidates) {
                    FilterChip(
                        selected = recognizedText == candidate,
                        onClick = { recognizedText = candidate },
                        label = { Text(candidate) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        OutlinedTextField(
            value = recognizedText,
            onValueChange = { if (it.length <= 2000) recognizedText = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.handwriting_edit_label)) },
            maxLines = 4,
        )

        Button(
            onClick = { onSendToConversation(recognizedText.trim()) },
            enabled = recognizedText.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
        ) {
            Text(label(R.string.send_to_conversation), style = MaterialTheme.typography.titleLarge)
        }
    }
}

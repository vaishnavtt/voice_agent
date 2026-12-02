package org.eldercompanion.app

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import java.util.Locale
import org.eldercompanion.app.handwriting.HandwritingScreen
import org.eldercompanion.app.healthcare.EmergencyHelpScreen
import org.eldercompanion.app.healthcare.RemindersScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = ViewModelProvider(this)[CompanionModel::class.java]
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Color(0xFF175C48),
                background = Color(0xFFF9F8F1),
                surface = Color(0xFFF9F8F1),
                secondaryContainer = Color(0xFFD7EBDF),
            )) { CompanionApp(model) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompanionApp(model: CompanionModel) {
    val context = LocalContext.current
    val resources = remember(context, model.locale) {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(model.locale))
        context.createConfigurationContext(configuration).resources
    }
    val label: (Int) -> String = { resources.getString(it) }
    BackHandler(model.currentScreen != AppScreen.HOME) { model.currentScreen = AppScreen.HOME }
    Scaffold { padding ->
        val frame = Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp)
        when (model.currentScreen) {
            AppScreen.CONVERSATION -> ConversationScreen(model, label, frame.imePadding())
            AppScreen.WRITE -> HandwritingScreen(
                locale = model.locale,
                onLocaleChange = { model.locale = it },
                label = label,
                onBack = { model.currentScreen = AppScreen.HOME },
                onSendToConversation = { model.submitHandwriting(it) },
                modifier = frame.imePadding(),
            )
            AppScreen.REMINDERS -> RemindersScreen(
                ownerId = model.ownerId,
                pendingProposal = model.pendingProposal,
                onClearProposal = model::clearPendingProposal,
                label = label,
                onBack = { model.currentScreen = AppScreen.HOME },
                modifier = frame.imePadding(),
            )
            AppScreen.HELP -> EmergencyHelpScreen(
                ownerId = model.ownerId,
                label = label,
                onBack = { model.currentScreen = AppScreen.HOME },
                modifier = frame.imePadding(),
            )
            AppScreen.HOME -> {
                Column(frame.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(label(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                    CompanionFace(model.reducedMotion, model.busy)
                    Text(label(R.string.companion), style = MaterialTheme.typography.bodyLarge)
                    Text(label(R.string.welcome), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium)
                    Text(label(R.string.language), style = MaterialTheme.typography.titleLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for ((code, name) in listOf("en-IN" to R.string.english, "ml-IN" to R.string.malayalam)) {
                            FilterChip(model.locale == code, { model.locale = code },
                                { Text(label(name)) }, modifier = Modifier.heightIn(min = 52.dp))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(label(R.string.reduced_motion), Modifier.weight(1f))
                        Switch(model.reducedMotion, { model.reducedMotion = it },
                            modifier = Modifier.semantics {
                                contentDescription = label(R.string.reduced_motion)
                            })
                    }
                    Button({ model.currentScreen = AppScreen.CONVERSATION }, Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
                        Text(label(R.string.type), style = MaterialTheme.typography.titleLarge)
                    }
                    Button({ model.currentScreen = AppScreen.WRITE }, Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
                        Text(label(R.string.write), style = MaterialTheme.typography.titleLarge)
                    }
                    Button({ model.currentScreen = AppScreen.REMINDERS }, Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
                        Text(label(R.string.reminders), style = MaterialTheme.typography.titleLarge)
                    }
                    Button(
                        { model.currentScreen = AppScreen.HELP },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                    ) {
                        Text(label(R.string.help), style = MaterialTheme.typography.titleLarge)
                    }
                    Column(Modifier.fillMaxWidth()) {
                        OutlinedButton({}, Modifier.fillMaxWidth().heightIn(min = 60.dp), enabled = false) {
                            Text(label(R.string.talk), style = MaterialTheme.typography.titleLarge)
                        }
                        Text(label(R.string.upcoming), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConversationScreen(model: CompanionModel, label: (Int) -> String, modifier: Modifier) {
    Column(modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ model.currentScreen = AppScreen.HOME }, Modifier.heightIn(min = 52.dp)) {
                Text(label(R.string.home))
            }
            if (model.signedIn) {
                OutlinedButton(model::signOut, Modifier.heightIn(min = 52.dp)) {
                    Text(label(R.string.sign_out))
                }
            }
        }
        Text(label(R.string.conversation), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium)
        val notice = if (model.busy) {
            if (model.signedIn) R.string.waiting else R.string.signing_in
        } else model.failure?.let {
            when (it) {
                Failure.SETUP -> R.string.error_setup
                Failure.SIGN_IN -> R.string.error_sign_in
                Failure.SESSION -> R.string.error_session
                Failure.OFFLINE -> R.string.error_offline
                Failure.TIMEOUT -> R.string.error_timeout
                Failure.BUSY -> R.string.error_busy
                Failure.INVALID -> R.string.error_invalid
                Failure.SERVICE -> R.string.error_service
            }
        }
        if (!model.signedIn) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label(R.string.disclosure), style = MaterialTheme.typography.bodyLarge)
                SignIn(model, label)
                Status(model, label, notice)
            if (model.pendingProposal != null) {
                Button(
                    { model.currentScreen = AppScreen.REMINDERS },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text(label(R.string.review_ai_proposal))
                }
            }
            }
        } else {
            val scroll = rememberLazyListState()
            LaunchedEffect(model.history.lastOrNull()) {
                if (model.history.isNotEmpty()) scroll.scrollToItem(model.history.lastIndex)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (model.history.isEmpty()) item { Text(label(R.string.start)) }
                items(model.history) { message ->
                    Surface(shape = MaterialTheme.shapes.medium,
                        color = if (message.user) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(label(if (message.user) R.string.you else R.string.companion),
                                style = MaterialTheme.typography.titleMedium)
                            Text(message.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            Status(model, label, notice)
            if (model.pendingProposal != null) {
                Button(
                    { model.currentScreen = AppScreen.REMINDERS },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text(label(R.string.review_ai_proposal))
                }
            }
            OutlinedTextField(model.draft, { if (it.length <= 2000) model.draft = it },
                Modifier.fillMaxWidth(), enabled = !model.busy, maxLines = 3,
                label = { Text(label(R.string.message)) })
            Button(model::send, Modifier.fillMaxWidth().heightIn(min = 56.dp),
                enabled = !model.busy && model.draft.isNotBlank()) { Text(label(R.string.send)) }
        }
    }
}

@Composable
private fun Status(model: CompanionModel, label: (Int) -> String, notice: Int?) {
    if (notice != null) {
        Text(label(notice), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge)
    }
    if (model.busy) {
        OutlinedButton(model::cancel, Modifier.heightIn(min = 52.dp)) { Text(label(R.string.cancel)) }
    }
}

@Composable
private fun SignIn(model: CompanionModel, label: (Int) -> String) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), enabled = !model.busy,
        label = { Text(label(R.string.email)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = !model.busy,
        label = { Text(label(R.string.password)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Button({ model.signIn(email, password); password = "" },
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        enabled = !model.busy && email.isNotBlank() && password.isNotEmpty()) { Text(label(R.string.sign_in)) }
}

@Composable
private fun CompanionFace(reducedMotion: Boolean, thinking: Boolean) {
    val shift = if (reducedMotion) 0f else {
        val transition = rememberInfiniteTransition(label = "Companion motion")
        val motion by transition.animateFloat(0f, 0.045f,
            infiniteRepeatable(tween(if (thinking) 800 else 1650), RepeatMode.Reverse), label = "Float")
        motion
    }
    Canvas(Modifier.size(106.dp)) {
        val x = size.width / 2
        val y = size.height * (0.52f - shift)
        val radius = size.minDimension * 0.40f
        val ink = Color(0xFF175C48)
        drawCircle(Color(0xFFD7EBDF), radius, Offset(x, y))
        drawCircle(ink, radius * .08f, Offset(x - radius * .30f, y - radius * .15f))
        drawCircle(ink, radius * .08f, Offset(x + radius * .30f, y - radius * .15f))
        drawArc(ink, 15f, 150f, false, Offset(x - radius * .25f, y),
            Size(radius * .50f, radius * .32f), style = Stroke(radius * .055f))
    }
}

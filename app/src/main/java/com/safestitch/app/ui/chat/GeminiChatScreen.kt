package com.safestitch.app.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.safestitch.app.AppContainer
import com.safestitch.app.audio.AudioTranscriptionService
import com.safestitch.app.chat.ChatMessage
import com.safestitch.app.chat.ChatRolePersona
import com.safestitch.app.chat.ChatSender
import com.safestitch.app.chat.FactoryChatContext
import com.safestitch.app.chat.SafetyChatService
import com.safestitch.app.ui.components.BackButton
import com.safestitch.app.ui.components.formatDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private val QUICK_PROMPTS = listOf(
    "Summarize open corrective actions",
    "What should I check on FE-101 extinguisher?",
    "Checklist rules for Electrical Panel EL-204",
    "How do I resolve EX-102 exit obstruction?",
)

/**
 * ViewModel that manages multi-turn chat history, specialist persona selection,
 * microphone voice transcription (`gemini-3.5-transcribe`), and Gemini API communication
 * (`gemini-4-hydrogen` / `gemini-3.1-flash-lite`) via [SafetyChatService].
 */
class ChatViewModel(
    private val chatService: SafetyChatService = SafetyChatService(),
    private val transcribeService: AudioTranscriptionService = AudioTranscriptionService(),
) : ViewModel() {

    private val _selectedPersona = MutableStateFlow(ChatRolePersona.SAFETY_AUDITOR)
    val selectedPersona: StateFlow<ChatRolePersona> = _selectedPersona.asStateFlow()

    private val _selectedModel = MutableStateFlow(ChatRolePersona.MODEL_GENERAL)
    val selectedModel: StateFlow<String> = _selectedModel.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(chatService.initialGreeting(ChatRolePersona.SAFETY_AUDITOR)),
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _draftInput = MutableStateFlow("")
    val draftInput: StateFlow<String> = _draftInput.asStateFlow()

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    private val _isRecordingAudio = MutableStateFlow(false)
    val isRecordingAudio: StateFlow<Boolean> = _isRecordingAudio.asStateFlow()

    private val _isTranscribingAudio = MutableStateFlow(false)
    val isTranscribingAudio: StateFlow<Boolean> = _isTranscribingAudio.asStateFlow()

    private val _lastTranscriptionStatus = MutableStateFlow<String?>(null)
    val lastTranscriptionStatus: StateFlow<String?> = _lastTranscriptionStatus.asStateFlow()

    fun updateDraftInput(text: String) {
        _draftInput.value = text
    }

    fun selectPersona(persona: ChatRolePersona) {
        _selectedPersona.value = persona
        _selectedModel.value = persona.defaultModel
    }

    fun selectModel(modelId: String) {
        _selectedModel.value = modelId
    }

    fun clearHistory() {
        _messages.value = listOf(chatService.initialGreeting(_selectedPersona.value))
    }

    fun microphoneDenied() {
        _lastTranscriptionStatus.value =
            "Microphone permission is off. Allow it in Settings › Apps › SafeStitch › Permissions to dictate a message."
    }

    fun toggleMicRecording(contextHint: String = "") {
        if (_isTranscribingAudio.value) return
        if (!_isRecordingAudio.value) {
            transcribeService.startMicrophoneRecording()
            _isRecordingAudio.value = true
            _lastTranscriptionStatus.value =
                "Recording microphone audio… Tap Stop to transcribe with ${AudioTranscriptionService.MODEL_TRANSCRIBE}."
        } else {
            _isRecordingAudio.value = false
            _isTranscribingAudio.value = true
            _lastTranscriptionStatus.value =
                "Transcribing audio with ${AudioTranscriptionService.MODEL_TRANSCRIBE}…"
            viewModelScope.launch {
                val result = transcribeService.stopAndTranscribe(contextHint = contextHint)
                _isTranscribingAudio.value = false
                val current = _draftInput.value
                _draftInput.value = if (current.isBlank()) result.text else "$current ${result.text}"
                _lastTranscriptionStatus.value = "Transcribed (${result.model}): \"${result.text}\""
            }
        }
    }

    fun sendPrompt(
        promptText: String,
        context: FactoryChatContext,
        onComplete: () -> Unit = {},
    ) {
        val trimmed = promptText.trim()
        if (trimmed.isEmpty() || _sending.value) return
        _draftInput.value = ""
        _sending.value = true
        viewModelScope.launch {
            val (updatedHistory, _) = chatService.sendMessage(
                userPrompt = trimmed,
                history = _messages.value,
                persona = _selectedPersona.value,
                modelId = _selectedModel.value,
                context = context,
            )
            _messages.value = updatedHistory
            _sending.value = false
            onComplete()
        }
    }
}

@Composable
fun ChatScreen(
    container: AppContainer,
    onBack: () -> Unit,
    chatViewModel: ChatViewModel = viewModel(),
) {
    GeminiChatScreen(
        container = container,
        onBack = onBack,
        chatViewModel = chatViewModel,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeminiChatScreen(
    container: AppContainer,
    onBack: () -> Unit,
    chatViewModel: ChatViewModel = viewModel(),
) {
    val checkpoints by remember { container.repository.observeCheckpoints() }.collectAsStateWithLifecycle(emptyList())
    val inspections by remember { container.repository.observeInspections() }.collectAsStateWithLifecycle(emptyList())
    val actions by remember { container.repository.observeActionRows() }.collectAsStateWithLifecycle(emptyList())
    val capturedPhotos by remember { container.repository.observeCapturedInspections() }.collectAsStateWithLifecycle(emptyList())

    val selectedPersona by chatViewModel.selectedPersona.collectAsStateWithLifecycle()
    val selectedModel by chatViewModel.selectedModel.collectAsStateWithLifecycle()
    val messages by chatViewModel.messages.collectAsStateWithLifecycle()
    val draftInput by chatViewModel.draftInput.collectAsStateWithLifecycle()
    val sending by chatViewModel.sending.collectAsStateWithLifecycle()
    val isRecordingAudio by chatViewModel.isRecordingAudio.collectAsStateWithLifecycle()
    val isTranscribingAudio by chatViewModel.isTranscribingAudio.collectAsStateWithLifecycle()
    val lastTranscriptionStatus by chatViewModel.lastTranscriptionStatus.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // Android asks for the microphone at run time; without it the recorder only captures silence.
    val appContext = LocalContext.current
    val askMicPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            chatViewModel.toggleMicRecording(contextHint = checkpoints.firstOrNull()?.code.orEmpty())
        } else {
            chatViewModel.microphoneDenied()
        }
    }

    fun toggleMicRecording() {
        val micAllowed = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!isRecordingAudio && !micAllowed) {
            askMicPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        chatViewModel.toggleMicRecording(
            contextHint = checkpoints.firstOrNull()?.code.orEmpty(),
        )
    }

    fun sendPrompt(promptText: String) {
        val context = FactoryChatContext(
            checkpoints = checkpoints,
            inspections = inspections,
            actions = actions,
            capturedPhotos = capturedPhotos,
        )
        chatViewModel.sendPrompt(
            promptText = promptText,
            context = context,
            onComplete = {
                scope.launch {
                    val currentMessages = chatViewModel.messages.value
                    if (currentMessages.isNotEmpty()) {
                        listState.animateScrollToItem(currentMessages.lastIndex)
                    }
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Safety Assistant Chat") },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    TextButton(
                        onClick = { chatViewModel.clearHistory() },
                        modifier = Modifier.testTag("chat-clear"),
                    ) {
                        Text("Clear")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .testTag("gemini-chat-screen"),
        ) {
            // Persona & Model Configuration Header
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("chat-role-card"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Specialist Role & System Instruction",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ChatRolePersona.entries.forEach { persona ->
                            FilterChip(
                                selected = selectedPersona == persona,
                                onClick = { chatViewModel.selectPersona(persona) },
                                label = { Text(persona.title) },
                                modifier = Modifier.testTag("chat-role-${persona.id}"),
                            )
                        }
                    }
                    Text(
                        text = selectedPersona.systemInstruction,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("chat-system-instruction"),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Model:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        ChatRolePersona.SUPPORTED_MODELS.forEach { (modelId, label) ->
                            FilterChip(
                                selected = selectedModel == modelId,
                                onClick = { chatViewModel.selectModel(modelId) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("chat-model-$modelId"),
                            )
                        }
                    }
                }
            }

            // Quick Prompt Suggestions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("chat-quick-prompts"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QUICK_PROMPTS.forEachIndexed { index, prompt ->
                    AssistChip(
                        onClick = { sendPrompt(prompt) },
                        label = { Text(prompt) },
                        modifier = Modifier.testTag("chat-quick-$index"),
                    )
                }
            }

            // Scrollable Multi-Turn Conversation Thread
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("chat-message-list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(messages, key = { it.id }) { msg ->
                    ChatMessageBubble(message = msg)
                }
            }

            // Message Input Bar with Microphone Audio Transcription (gemini-3.5-transcribe)
            Surface(
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    lastTranscriptionStatus?.let { statusText ->
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("chat-transcribe-status"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            enabled = !isTranscribingAudio && !sending,
                            onClick = ::toggleMicRecording,
                            modifier = Modifier.testTag("chat-mic-record"),
                        ) {
                            Text(
                                when {
                                    isRecordingAudio -> "Stop Mic"
                                    isTranscribingAudio -> "…"
                                    else -> "Mic"
                                },
                            )
                        }
                        OutlinedTextField(
                            value = draftInput,
                            onValueChange = { chatViewModel.updateDraftInput(it) },
                            placeholder = { Text("Ask or use Mic (gemini-3.5-transcribe)…") },
                            singleLine = false,
                            maxLines = 3,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("chat-input"),
                        )
                        Button(
                            enabled = draftInput.isNotBlank() && !sending && !isRecordingAudio,
                            onClick = { sendPrompt(draftInput) },
                            modifier = Modifier.testTag("chat-send"),
                        ) {
                            Text(if (sending) "…" else "Send")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(message: ChatMessage) {
    val isUser = message.sender == ChatSender.USER
    val alignment = if (isUser) Alignment.End else Alignment.Start
    val containerColor = if (isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (isUser) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat-msg-${message.id}"),
        horizontalAlignment = alignment,
    ) {
        Card(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp,
            ),
            colors = CardDefaults.cardColors(
                containerColor = containerColor,
                contentColor = contentColor,
            ),
            modifier = Modifier.fillMaxWidth(0.9f),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isUser) "You" else "${message.rolePersona.title} (${message.modelId})",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = formatDateTime(message.timestamp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

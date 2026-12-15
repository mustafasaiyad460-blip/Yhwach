package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ApiKeyTestState
import com.example.model.ArushiUiState
import com.example.model.AssistantState
import com.example.model.AudioPipelineLog
import com.example.model.ChatMessage
import com.example.model.GeminiApiConfig
import com.example.model.GeminiApiMode
import com.example.model.LogSeverity
import com.example.ui.theme.CrimsonCloak
import com.example.ui.theme.ErrorCrimson
import com.example.ui.theme.ImperialGold
import com.example.ui.theme.ImperialGoldBorder
import com.example.ui.theme.ImperialGoldBright
import com.example.ui.theme.ImperialGoldGlow
import com.example.ui.theme.ImperialGoldMuted
import com.example.ui.theme.ListeningGold
import com.example.ui.theme.ObsidianElevated
import com.example.ui.theme.ObsidianGlassCard
import com.example.ui.theme.ObsidianPanel
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OnlineEmerald
import com.example.ui.theme.TextDimAsh
import com.example.ui.theme.TextGoldLight
import com.example.ui.theme.TextMutedSilver
import com.example.ui.theme.TextWarmWhite

@Composable
fun YhwachChatSection(
    uiState: ArushiUiState,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianPanel.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier.fillMaxSize()
    ) {
        if (uiState.messages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AlmightyEyeEmblem(modifier = Modifier.size(64.dp))
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        color = ImperialGoldBright
                    )
                    Text(
                        text = stringResource(R.string.chat_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMutedSilver,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(uiState.messages, key = { it.id }) { msg ->
                    YhwachChatBubble(msg)
                }
            }
        }
    }
}

@Composable
private fun YhwachChatBubble(message: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (message.isUser) CrimsonCloak.copy(alpha = 0.72f) else ObsidianElevated.copy(alpha = 0.94f),
            border = BorderStroke(
                1.dp,
                if (message.isUser) ImperialGoldMuted.copy(alpha = 0.6f) else ImperialGoldBorder
            ),
            modifier = Modifier.fillMaxWidth(0.86f)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (message.isUser) "You" else "Yhwach",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (message.isUser) TextGoldLight else ImperialGoldBright,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = buildString {
                            if (message.isVoice) append("Voice • ")
                            append(message.timestampLabel)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMutedSilver
                    )
                }
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextWarmWhite
                )
            }
        }
    }
}

@Composable
fun YhwachTasksSection(
    uiState: ArushiUiState,
    onAddTask: (String) -> Unit,
    onToggleTask: (Long) -> Unit,
    onDeleteTask: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var taskDraft by rememberSaveable { mutableStateOf("") }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianPanel.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Imperial Tasks",
                style = MaterialTheme.typography.headlineSmall,
                color = ImperialGoldBright
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ObsidianElevated,
                    border = BorderStroke(1.dp, ImperialGoldBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (taskDraft.isEmpty()) {
                            Text(
                                text = "Add a new task…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextDimAsh
                            )
                        }
                        BasicTextField(
                            value = taskDraft,
                            onValueChange = { taskDraft = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextWarmWhite),
                            cursorBrush = SolidColor(ImperialGoldBright),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("task_input_field")
                        )
                    }
                }

                Button(
                    onClick = {
                        if (taskDraft.isNotBlank()) {
                            onAddTask(taskDraft)
                            taskDraft = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ImperialGold,
                        contentColor = ObsidianVoid
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("add_task_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.cd_add_task)
                    )
                }
            }

            if (uiState.tasks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.tasks_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMutedSilver,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.tasks, key = { it.id }) { task ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = ObsidianElevated,
                            border = BorderStroke(0.8.dp, ImperialGoldMuted.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleTask(task.id) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (task.isCompleted) {
                                        Icons.Filled.CheckCircle
                                    } else {
                                        Icons.Filled.RadioButtonUnchecked
                                    },
                                    contentDescription = null,
                                    tint = if (task.isCompleted) OnlineEmerald else ImperialGold,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = task.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (task.isCompleted) TextMutedSilver else TextWarmWhite,
                                    textDecoration = if (task.isCompleted) TextDecoration.LineThrough else TextDecoration.None,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { onDeleteTask(task.id) },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = stringResource(R.string.cd_delete_task),
                                        tint = TextMutedSilver
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun YhwachCompanionSection(
    uiState: ArushiUiState,
    onToggleVoice: () -> Unit,
    onToggleMute: () -> Unit,
    onInterrupt: () -> Unit,
    onTestSpeaker: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeEnergy = if (uiState.assistantState == AssistantState.SPEAKING) {
        uiState.outputAudioLevel
    } else {
        uiState.micLevel
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianPanel.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Almighty Companion Mode",
                style = MaterialTheme.typography.headlineSmall,
                color = ImperialGoldBright
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(152.dp)
                    .clip(CircleShape)
                    .background(ObsidianVoid.copy(alpha = 0.8f))
                    .border(1.5.dp, ImperialGoldBright, CircleShape)
                    .clickable(onClick = onToggleVoice)
            ) {
                AlmightyEyeEmblem(
                    pulseIntensity = activeEnergy,
                    modifier = Modifier.size(116.dp)
                )
            }

            Text(
                text = when (uiState.assistantState) {
                    AssistantState.IDLE -> "Tap the Almighty Eye or Voice On to summon real-time conversation"
                    AssistantState.CONNECTING -> stringResource(R.string.state_connecting)
                    AssistantState.LISTENING -> if (uiState.isMicMuted) "Microphone muted" else "Yhwach is listening…"
                    AssistantState.SPEAKING -> stringResource(R.string.state_speaking)
                    AssistantState.ERROR -> uiState.errorMessage ?: stringResource(R.string.state_error)
                },
                style = MaterialTheme.typography.bodyLarge,
                color = if (uiState.assistantState == AssistantState.ERROR) ErrorCrimson else TextGoldLight,
                textAlign = TextAlign.Center
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onToggleMute,
                    enabled = uiState.isSessionActive,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = ObsidianElevated,
                        contentColor = ImperialGoldBright
                    )
                ) {
                    Icon(
                        imageVector = if (uiState.isMicMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = stringResource(
                            if (uiState.isMicMuted) R.string.cd_unmute_mic else R.string.cd_mute_mic
                        ),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (uiState.isMicMuted) "Unmute" else "Mute")
                }

                if (uiState.assistantState == AssistantState.SPEAKING) {
                    FilledTonalButton(
                        onClick = onInterrupt,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = CrimsonCloak,
                            contentColor = TextWarmWhite
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Filled.StopCircle,
                            contentDescription = stringResource(R.string.cd_interrupt_yhwach),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_interrupt))
                    }
                } else {
                    FilledTonalButton(
                        onClick = onTestSpeaker,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = ObsidianElevated,
                            contentColor = ImperialGoldBright
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VolumeUp,
                            contentDescription = stringResource(R.string.cd_test_speaker),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("440Hz Test")
                    }
                }
            }

            MyPersonalityCard(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun YhwachSettingsSection(
    uiState: ArushiUiState,
    onUpdateApiMode: (GeminiApiMode) -> Unit,
    onSaveCustomApiKey: (String) -> Unit,
    onClearCustomApiKey: () -> Unit,
    onTestCustomApiKey: (String) -> Unit,
    onSelectLiveModel: (String) -> Unit,
    onSelectTextModel: (String) -> Unit,
    onSelectVoiceName: (String) -> Unit,
    onTestSpeaker: () -> Unit,
    onToggleMute: () -> Unit,
    onGrantContacts: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    var apiKeyDraft by rememberSaveable(uiState.apiConfig.customApiKey) {
        mutableStateOf(uiState.apiConfig.customApiKey)
    }
    var revealKey by rememberSaveable { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianPanel.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. GEMINI API OPTION CARD
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = ObsidianElevated,
                    border = BorderStroke(1.dp, ImperialGoldBright.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("gemini_api_option_card")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = null,
                                tint = ImperialGoldBright,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.gemini_api_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ImperialGoldBright
                                )
                                Text(
                                    text = stringResource(R.string.gemini_api_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextMutedSilver
                                )
                            }
                        }

                        // Provider Mode Selector Pills
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ModeOptionPill(
                                label = stringResource(R.string.gemini_mode_builtin),
                                selected = uiState.apiConfig.mode == GeminiApiMode.FIREBASE_AI_BUILTIN,
                                testTag = "gemini_mode_builtin_button",
                                onClick = { onUpdateApiMode(GeminiApiMode.FIREBASE_AI_BUILTIN) },
                                modifier = Modifier.weight(1f)
                            )
                            ModeOptionPill(
                                label = stringResource(R.string.gemini_mode_custom),
                                selected = uiState.apiConfig.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY,
                                testTag = "gemini_mode_custom_button",
                                onClick = { onUpdateApiMode(GeminiApiMode.CUSTOM_GEMINI_API_KEY) },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (uiState.apiConfig.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ObsidianVoid,
                                border = BorderStroke(1.dp, ImperialGoldBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(start = 12.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier.weight(1f),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (apiKeyDraft.isEmpty()) {
                                            Text(
                                                text = stringResource(R.string.gemini_api_key_placeholder),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = TextDimAsh
                                            )
                                        }
                                        BasicTextField(
                                            value = apiKeyDraft,
                                            onValueChange = { apiKeyDraft = it },
                                            singleLine = true,
                                            visualTransformation = if (revealKey) {
                                                VisualTransformation.None
                                            } else {
                                                PasswordVisualTransformation()
                                            },
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextWarmWhite),
                                            cursorBrush = SolidColor(ImperialGoldBright),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("gemini_api_key_input")
                                        )
                                    }
                                    IconButton(
                                        onClick = { revealKey = !revealKey },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = if (revealKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            contentDescription = stringResource(R.string.cd_toggle_key_visibility),
                                            tint = ImperialGold
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onSaveCustomApiKey(apiKeyDraft) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ImperialGold,
                                        contentColor = ObsidianVoid
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("gemini_save_key_button")
                                ) {
                                    Text(stringResource(R.string.gemini_save_key), maxLines = 1)
                                }

                                FilledTonalButton(
                                    onClick = { onTestCustomApiKey(apiKeyDraft) },
                                    enabled = apiKeyDraft.isNotBlank() && uiState.apiKeyTestState != ApiKeyTestState.Testing,
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = ObsidianVoid,
                                        contentColor = ImperialGoldBright
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("gemini_test_key_button")
                                ) {
                                    if (uiState.apiKeyTestState == ApiKeyTestState.Testing) {
                                        CircularProgressIndicator(
                                            color = ImperialGoldBright,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    } else {
                                        Text(stringResource(R.string.gemini_test_key), maxLines = 1)
                                    }
                                }

                                FilledTonalButton(
                                    onClick = {
                                        apiKeyDraft = ""
                                        onClearCustomApiKey()
                                    },
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = CrimsonCloak.copy(alpha = 0.6f),
                                        contentColor = TextWarmWhite
                                    ),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("gemini_clear_key_button")
                                ) {
                                    Text(stringResource(R.string.gemini_clear_key), maxLines = 1)
                                }
                            }

                            when (val testState = uiState.apiKeyTestState) {
                                is ApiKeyTestState.Success -> Text(
                                    text = "✓ ${testState.message}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OnlineEmerald
                                )
                                is ApiKeyTestState.Failure -> Text(
                                    text = testState.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ErrorCrimson
                                )
                                else -> Unit
                            }
                        } else {
                            Text(
                                text = "✓ Built-in Firebase AI Logic active — no API key needed.",
                                style = MaterialTheme.typography.labelSmall,
                                color = OnlineEmerald
                            )
                        }

                        // Live Voice Model Picker
                        OptionChipRow(
                            title = "Live Voice Model",
                            options = GeminiApiConfig.LIVE_MODEL_OPTIONS,
                            selected = uiState.apiConfig.liveModel,
                            onSelect = onSelectLiveModel
                        )

                        // Voice Persona Picker
                        OptionChipRow(
                            title = "Voice Persona",
                            options = GeminiApiConfig.VOICE_OPTIONS,
                            selected = uiState.apiConfig.voiceName,
                            onSelect = onSelectVoiceName
                        )

                        // Text Chat Model Picker
                        OptionChipRow(
                            title = "Chat Model",
                            options = GeminiApiConfig.TEXT_MODEL_OPTIONS,
                            selected = uiState.apiConfig.textModel,
                            onSelect = onSelectTextModel
                        )
                    }
                }
            }

            // 2. AUDIO & LIVE PIPELINE TELEMETRY
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.diagnostics_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = ImperialGoldBright
                        )
                        Text(
                            text = stringResource(R.string.diagnostics_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMutedSilver
                        )
                    }
                    IconButton(
                        onClick = onClearLogs,
                        modifier = Modifier.testTag("clear_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = stringResource(R.string.cd_clear_logs),
                            tint = ImperialGold
                        )
                    }
                }
            }

            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ObsidianElevated,
                    border = BorderStroke(0.8.dp, ImperialGoldMuted.copy(alpha = 0.5f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        TelemetryLine("Provider", uiState.telemetry.activeProvider)
                        TelemetryLine("Live Model", uiState.telemetry.activeModel)
                        TelemetryLine("Output Graph", "${uiState.telemetry.audioTrackState} • ${uiState.telemetry.outputSampleRateHz}Hz PCM16")
                        TelemetryLine("MIME", uiState.telemetry.outputMimeType)
                        TelemetryLine(
                            "Frames",
                            "TX ${uiState.telemetry.chunksSent} • RX ${uiState.telemetry.chunksReceived} • Played ${uiState.telemetry.chunksPlayed}"
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onTestSpeaker,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ImperialGold,
                            contentColor = ObsidianVoid
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("diagnostics_test_speaker_button")
                    ) {
                        Icon(Icons.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_test_speaker), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    FilledTonalButton(
                        onClick = onGrantContacts,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = ObsidianElevated,
                            contentColor = ImperialGoldBright
                        ),
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Call, contentDescription = stringResource(R.string.cd_grant_contacts), modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Contacts")
                    }
                }
            }

            if (uiState.isSessionActive) {
                item {
                    FilledTonalButton(
                        onClick = onToggleMute,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = ObsidianElevated,
                            contentColor = ImperialGoldBright
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = if (uiState.isMicMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (uiState.isMicMuted) "Unmute Microphone" else "Mute Microphone")
                    }
                }
            }

            if (uiState.diagnosticLogs.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.diagnostics_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextDimAsh,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                    )
                }
            } else {
                items(uiState.diagnosticLogs) { log ->
                    PipelineLogCard(log)
                }
            }
        }
    }
}

@Composable
private fun ModeOptionPill(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) ImperialGoldGlow.copy(alpha = 0.36f) else ObsidianVoid,
        border = BorderStroke(
            width = if (selected) 1.3.dp else 0.8.dp,
            color = if (selected) ImperialGoldBright else ImperialGoldMuted.copy(alpha = 0.45f)
        ),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) ImperialGoldBright else TextMutedSilver,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun OptionChipRow(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = TextMutedSilver
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { option ->
                val isSelected = option == selected
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) ImperialGold.copy(alpha = 0.22f) else ObsidianVoid,
                    border = BorderStroke(
                        width = if (isSelected) 1.1.dp else 0.7.dp,
                        color = if (isSelected) ImperialGoldBright else ImperialGoldMuted.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelect(option) }
                ) {
                    Text(
                        text = option,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) ImperialGoldBright else TextMutedSilver,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextMutedSilver)
        Text(value, style = MaterialTheme.typography.labelSmall, color = TextGoldLight, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PipelineLogCard(log: AudioPipelineLog) {
    val accent = when (log.severity) {
        LogSeverity.AUDIO -> ListeningGold
        LogSeverity.TOOL -> OnlineEmerald
        LogSeverity.ERROR -> ErrorCrimson
        LogSeverity.INFO -> ImperialGold
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = ObsidianVoid.copy(alpha = 0.8f),
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(log.stage, style = MaterialTheme.typography.labelSmall, color = accent, fontWeight = FontWeight.SemiBold)
                Text(log.timestamp, style = MaterialTheme.typography.labelSmall, color = TextDimAsh)
            }
            Text(log.detail, style = MaterialTheme.typography.bodyMedium, color = TextWarmWhite)
        }
    }
}

@Composable
fun YhwachAboutSection(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianPanel.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            AlmightyEyeEmblem(modifier = Modifier.size(72.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.displaySmall,
                color = ImperialGoldBright
            )
            Text(
                text = stringResource(R.string.assistant_tagline),
                style = MaterialTheme.typography.titleMedium,
                color = ImperialGold
            )
            Text(
                text = stringResource(R.string.about_description),
                style = MaterialTheme.typography.bodyLarge,
                color = TextWarmWhite,
                textAlign = TextAlign.Center
            )

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = ObsidianGlassCard,
                border = BorderStroke(0.8.dp, ImperialGoldBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Supported Android Voice Actions", style = MaterialTheme.typography.titleMedium, color = ImperialGoldBright)
                    Text("• Open WhatsApp, YouTube, Instagram, Spotify, Maps, Chrome, Gmail, Settings", style = MaterialTheme.typography.bodyMedium, color = TextMutedSilver)
                    Text("• Open validated HTTPS websites in your browser", style = MaterialTheme.typography.bodyMedium, color = TextMutedSilver)
                    Text("• Dial phone numbers or search & call contacts by name", style = MaterialTheme.typography.bodyMedium, color = TextMutedSilver)
                    Text("• Automatic multi-language voice conversation (Hindi, English, Hinglish, Marathi, Gujarati, Tamil, Telugu & more)", style = MaterialTheme.typography.bodyMedium, color = TextMutedSilver)
                }
            }

            MyPersonalityCard(modifier = Modifier.fillMaxWidth())
        }
    }
}

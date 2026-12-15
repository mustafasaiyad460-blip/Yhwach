package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ArushiUiState
import com.example.model.AssistantState
import com.example.model.YhwachSection
import com.example.ui.theme.ConnectingGold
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
import com.example.ui.theme.SpeakingAmber
import com.example.ui.theme.TextDimAsh
import com.example.ui.theme.TextGoldLight
import com.example.ui.theme.TextMutedSilver
import com.example.ui.theme.TextWarmWhite

/**
 * Left golden-bordered obsidian navigation sidebar matching the Yhwach reference interface.
 */
@Composable
fun YhwachSidebarContent(
    uiState: ArushiUiState,
    onSelectSection: (YhwachSection) -> Unit,
    onToggleVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeEnergy = when (uiState.assistantState) {
        AssistantState.SPEAKING -> uiState.outputAudioLevel
        AssistantState.LISTENING -> uiState.micLevel
        else -> 0f
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(ObsidianPanel)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(ImperialGoldBorder, ImperialGoldMuted.copy(alpha = 0.35f), ImperialGoldBorder)
                ),
                shape = RoundedCornerShape(20.dp)
            )
            .padding(horizontal = 14.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            AlmightyEyeEmblem(
                pulseIntensity = activeEnergy,
                modifier = Modifier.size(66.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.displaySmall,
                color = ImperialGoldBright,
                modifier = Modifier.testTag("sidebar_yhwach_title")
            )
            Text(
                text = stringResource(R.string.assistant_tagline),
                style = MaterialTheme.typography.labelSmall,
                color = TextMutedSilver,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(22.dp))

            SidebarNavItem(
                icon = Icons.Outlined.Home,
                label = stringResource(R.string.nav_home),
                selected = uiState.currentSection == YhwachSection.HOME,
                testTag = "nav_home_button",
                onClick = { onSelectSection(YhwachSection.HOME) }
            )
            SidebarNavItem(
                icon = Icons.Outlined.ChatBubbleOutline,
                label = stringResource(R.string.nav_chat),
                selected = uiState.currentSection == YhwachSection.CHAT,
                testTag = "nav_chat_button",
                onClick = { onSelectSection(YhwachSection.CHAT) }
            )
            SidebarNavItem(
                icon = Icons.Outlined.CheckBox,
                label = stringResource(R.string.nav_tasks),
                selected = uiState.currentSection == YhwachSection.TASKS,
                testTag = "nav_tasks_button",
                onClick = { onSelectSection(YhwachSection.TASKS) }
            )
            SidebarNavItem(
                icon = Icons.Outlined.Groups,
                label = stringResource(R.string.nav_companion),
                selected = uiState.currentSection == YhwachSection.COMPANION,
                testTag = "nav_companion_button",
                onClick = { onSelectSection(YhwachSection.COMPANION) }
            )
            SidebarNavItem(
                icon = Icons.Outlined.Settings,
                label = stringResource(R.string.nav_settings),
                selected = uiState.currentSection == YhwachSection.SETTINGS,
                testTag = "nav_settings_button",
                onClick = { onSelectSection(YhwachSection.SETTINGS) }
            )
            SidebarNavItem(
                icon = Icons.Outlined.Info,
                label = stringResource(R.string.nav_about),
                selected = uiState.currentSection == YhwachSection.ABOUT,
                testTag = "nav_about_button",
                onClick = { onSelectSection(YhwachSection.ABOUT) }
            )
        }

        // Bottom Online / Ready to assist status badge
        OnlineStatusCard(
            uiState = uiState,
            onClick = onToggleVoice,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SidebarNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val bgBrush = if (selected) {
        Brush.horizontalGradient(
            listOf(
                ImperialGoldGlow.copy(alpha = 0.42f),
                ImperialGoldMuted.copy(alpha = 0.22f)
            )
        )
    } else {
        SolidColor(Color.Transparent)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgBrush)
            .then(
                if (selected) {
                    Modifier.border(1.2.dp, ImperialGoldBright.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag(testTag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) ImperialGoldBright else TextMutedSilver,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = if (selected) TextGoldLight else TextMutedSilver,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun OnlineStatusCard(
    uiState: ArushiUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dotColor = when (uiState.assistantState) {
        AssistantState.ERROR -> ErrorCrimson
        AssistantState.CONNECTING -> ConnectingGold
        AssistantState.SPEAKING -> SpeakingAmber
        AssistantState.LISTENING -> ListeningGold
        AssistantState.IDLE -> OnlineEmerald
    }
    val statusTitle = when (uiState.assistantState) {
        AssistantState.IDLE -> stringResource(R.string.status_online)
        AssistantState.CONNECTING -> stringResource(R.string.voice_connecting)
        AssistantState.LISTENING -> stringResource(R.string.state_listening)
        AssistantState.SPEAKING -> "Speaking"
        AssistantState.ERROR -> "Offline"
    }
    val statusSubtitle = when (uiState.assistantState) {
        AssistantState.IDLE -> stringResource(R.string.status_ready)
        AssistantState.CONNECTING -> "Gemini Live"
        AssistantState.LISTENING -> if (uiState.isMicMuted) "Mic muted" else "Voice active"
        AssistantState.SPEAKING -> "Audio live"
        AssistantState.ERROR -> "Tap to retry"
    }

    val activeEnergy = if (uiState.assistantState == AssistantState.SPEAKING) {
        uiState.outputAudioLevel
    } else {
        uiState.micLevel
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ObsidianGlassCard,
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag("online_status_card")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GoldenVoiceBars(
                energy = activeEnergy,
                isActive = uiState.isSessionActive,
                modifier = Modifier.size(width = 24.dp, height = 22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = statusTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = dotColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = statusSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMutedSilver,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Right floating Quick Actions panel matching the Yhwach reference UI.
 */
@Composable
fun QuickActionsCard(
    onAskAnything: () -> Unit,
    onSetTask: () -> Unit,
    onExplainSomething: () -> Unit,
    onSummonCompanion: () -> Unit,
    onJustTalk: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = ObsidianGlassCard,
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier.testTag("quick_actions_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 2.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Bolt,
                    contentDescription = null,
                    tint = ImperialGoldBright,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.quick_actions_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = ImperialGoldBright
                )
            }

            QuickActionPill(
                icon = Icons.Outlined.ChatBubbleOutline,
                label = stringResource(R.string.quick_ask_anything),
                testTag = "quick_ask_anything",
                onClick = onAskAnything
            )
            QuickActionPill(
                icon = Icons.Outlined.TaskAlt,
                label = stringResource(R.string.quick_set_task),
                testTag = "quick_set_task",
                onClick = onSetTask
            )
            QuickActionPill(
                icon = Icons.Outlined.School,
                label = stringResource(R.string.quick_explain),
                testTag = "quick_explain",
                onClick = onExplainSomething
            )
            QuickActionPill(
                icon = Icons.Outlined.Groups,
                label = stringResource(R.string.quick_summon_companion),
                testTag = "quick_summon_companion",
                onClick = onSummonCompanion
            )
            QuickActionPill(
                icon = Icons.Filled.StarOutline,
                label = stringResource(R.string.quick_just_talk),
                testTag = "quick_just_talk",
                onClick = onJustTalk
            )
        }
    }
}

@Composable
private fun QuickActionPill(
    icon: ImageVector,
    label: String,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianElevated.copy(alpha = 0.85f),
        border = BorderStroke(0.8.dp, ImperialGoldMuted.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ImperialGoldBright,
                modifier = Modifier.size(19.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = TextWarmWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Right floating My Personality card matching the Yhwach reference UI.
 */
@Composable
fun MyPersonalityCard(
    modifier: Modifier = Modifier
) {
    val traits = listOf(
        stringResource(R.string.trait_cold_calculative),
        stringResource(R.string.trait_all_knowing),
        stringResource(R.string.trait_dominant_support),
        stringResource(R.string.trait_always_with_you)
    )

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = ObsidianGlassCard,
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = modifier.testTag("personality_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = ImperialGoldBright,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.personality_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = ImperialGoldBright
                )
            }

            traits.forEach { trait ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircleOutline,
                        contentDescription = null,
                        tint = ImperialGold,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = trait,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextWarmWhite
                    )
                }
            }
        }
    }
}

/**
 * Bottom floating golden-bordered input bar + Voice On/Live button matching the reference UI.
 */
@Composable
fun YhwachBottomInputBar(
    uiState: ArushiUiState,
    onDraftChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onToggleVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isVoiceActive = uiState.isSessionActive
    val isConnecting = uiState.assistantState == AssistantState.CONNECTING
    val activeEnergy = if (uiState.assistantState == AssistantState.SPEAKING) {
        uiState.outputAudioLevel
    } else {
        uiState.micLevel
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Golden-bordered message pill
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = ObsidianPanel.copy(alpha = 0.92f),
            border = BorderStroke(1.2.dp, ImperialGoldBright.copy(alpha = 0.85f)),
            modifier = Modifier
                .weight(1f)
                .height(54.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Mic,
                    contentDescription = null,
                    tint = ImperialGold.copy(alpha = 0.85f),
                    modifier = Modifier.size(19.dp)
                )

                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (uiState.inputDraft.isEmpty()) {
                        Text(
                            text = stringResource(R.string.input_placeholder),
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextDimAsh,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = uiState.inputDraft,
                        onValueChange = onDraftChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextWarmWhite),
                        cursorBrush = SolidColor(ImperialGoldBright),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSendMessage() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("message_input_field")
                    )
                }

                // Golden send orb
                Surface(
                    shape = CircleShape,
                    color = ImperialGoldGlow.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, ImperialGoldBright.copy(alpha = 0.85f))
                ) {
                    IconButton(
                        onClick = onSendMessage,
                        enabled = uiState.inputDraft.isNotBlank() && !uiState.isSendingText,
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("send_message_button")
                    ) {
                        if (uiState.isSendingText) {
                            CircularProgressIndicator(
                                color = ImperialGoldBright,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.cd_send_message),
                                tint = ImperialGoldBright,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // Right Voice On / Voice Live golden capsule button
        val voiceBg = if (isVoiceActive) {
            Brush.verticalGradient(listOf(ImperialGoldGlow.copy(alpha = 0.55f), ObsidianElevated))
        } else {
            Brush.verticalGradient(listOf(ObsidianElevated, ObsidianVoid))
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .height(54.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(voiceBg)
                .border(
                    width = if (isVoiceActive) 1.5.dp else 1.2.dp,
                    color = if (isVoiceActive) ImperialGoldBright else ImperialGoldBorder,
                    shape = RoundedCornerShape(18.dp)
                )
                .clickable(onClick = onToggleVoice)
                .minimumInteractiveComponentSize()
                .padding(horizontal = 14.dp)
                .testTag("power_mic_button")
        ) {
            if (isConnecting) {
                CircularProgressIndicator(
                    color = ImperialGoldBright,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                GoldenVoiceBars(
                    energy = activeEnergy,
                    isActive = isVoiceActive,
                    modifier = Modifier.size(width = 24.dp, height = 18.dp)
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = when {
                    isConnecting -> stringResource(R.string.voice_connecting)
                    isVoiceActive -> stringResource(R.string.voice_live)
                    else -> stringResource(R.string.voice_on)
                },
                style = MaterialTheme.typography.labelSmall,
                color = ImperialGoldBright,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

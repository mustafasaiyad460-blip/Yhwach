package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.model.ArushiUiState
import com.example.model.AssistantState
import com.example.model.VoiceEngineMode
import com.example.model.YhwachSection
import com.example.ui.components.AlmightyEyeEmblem
import com.example.ui.components.MyPersonalityCard
import com.example.ui.components.QuickActionsCard
import com.example.ui.components.TestAnimationButton
import com.example.ui.components.TestVoiceButton
import com.example.ui.components.YhwachAboutSection
import com.example.ui.components.YhwachAnimatedPortraitBackdrop
import com.example.ui.components.YhwachBottomInputBar
import com.example.ui.components.YhwachChatSection
import com.example.ui.components.YhwachCompanionSection
import com.example.ui.components.YhwachErrorBanner
import com.example.ui.components.YhwachSettingsSection
import com.example.ui.components.YhwachSidebarContent
import com.example.ui.components.YhwachTasksSection
import com.example.ui.theme.CrimsonCloak
import com.example.ui.theme.ErrorCrimson
import com.example.ui.theme.ImperialGold
import com.example.ui.theme.ImperialGoldBorder
import com.example.ui.theme.ImperialGoldBright
import com.example.ui.theme.ListeningGold
import com.example.ui.theme.ObsidianElevated
import com.example.ui.theme.ObsidianGlassCard
import com.example.ui.theme.ObsidianPanel
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OnlineEmerald
import com.example.ui.theme.SpeakingAmber
import com.example.ui.theme.TextGoldLight
import com.example.ui.theme.TextMutedSilver
import com.example.ui.theme.TextWarmWhite
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@Composable
fun ArushiScreen(
    viewModel: ArushiViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()

    BackHandler(enabled = uiState.currentSection != YhwachSection.HOME) {
        viewModel.selectSection(YhwachSection.HOME)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startLiveSession()
        } else {
            viewModel.onMicPermissionDenied()
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onContactsPermissionResult(granted)
    }

    val onToggleVoice: () -> Unit = {
        if (uiState.isSessionActive || uiState.assistantState == AssistantState.CONNECTING) {
            viewModel.stopLiveSession()
        } else {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                viewModel.startLiveSession()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val onAskAnything: () -> Unit = { viewModel.selectSection(YhwachSection.CHAT) }
    val onSetTask: () -> Unit = { viewModel.selectSection(YhwachSection.TASKS) }
    val onExplainSomething: () -> Unit = {
        viewModel.sendTypedMessage(
            explicitText = "Explain something fascinating to me in your Almighty style.",
            openChatAfterSend = true
        )
    }
    val onSummonCompanion: () -> Unit = {
        viewModel.selectSection(YhwachSection.COMPANION)
        if (!uiState.isSessionActive && uiState.assistantState != AssistantState.CONNECTING) {
            onToggleVoice()
        }
    }
    val onJustTalk: () -> Unit = {
        if (!uiState.isSessionActive && uiState.assistantState != AssistantState.CONNECTING) {
            onToggleVoice()
        } else {
            viewModel.selectSection(YhwachSection.COMPANION)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = Color.Transparent,
                modifier = Modifier
                    .width(276.dp)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(10.dp)
            ) {
                YhwachSidebarContent(
                    uiState = uiState,
                    mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                    micLevelFlow = viewModel.micLevelFlow,
                    onSelectSection = { section ->
                        viewModel.selectSection(section)
                        coroutineScope.launch { drawerState.close() }
                    },
                    onToggleVoice = {
                        coroutineScope.launch { drawerState.close() }
                        onToggleVoice()
                    }
                )
            }
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianVoid)
        ) {
            // Static untouched Yhwach portrait + zero-lag isolated facial overlay canvas
            YhwachAnimatedPortraitBackdrop(
                assistantState = uiState.assistantState,
                isTestingAnimation = uiState.isTestingAnimation,
                mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                micLevelFlow = viewModel.micLevelFlow,
                blinkPulseCounter = uiState.animationTestBlinkPulse
            )

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding()
            ) {
                val isWideScreen = maxWidth >= 700.dp

                if (isWideScreen) {
                    Row(
                        modifier = Modifier.fillMaxSize().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        YhwachSidebarContent(
                            uiState = uiState,
                            mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                            micLevelFlow = viewModel.micLevelFlow,
                            onSelectSection = viewModel::selectSection,
                            onToggleVoice = onToggleVoice,
                            modifier = Modifier.width(228.dp)
                        )

                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            YhwachErrorBanner(
                                errorMessage = uiState.errorMessage,
                                onDismiss = viewModel::dismissError,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )

                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                when (uiState.currentSection) {
                                    YhwachSection.HOME -> {
                                        Row(
                                            modifier = Modifier.fillMaxSize(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.Bottom
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                                    .padding(end = 12.dp, bottom = 12.dp),
                                                verticalArrangement = Arrangement.Bottom,
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    TestVoiceButton(
                                                        isSpeaking = uiState.assistantState == AssistantState.SPEAKING,
                                                        amplitudeFlow = viewModel.mouthAmplitudeFlow,
                                                        onClick = viewModel::testYhwachVoice
                                                    )
                                                    TestAnimationButton(
                                                        isTesting = uiState.isTestingAnimation,
                                                        amplitudeFlow = viewModel.mouthAmplitudeFlow,
                                                        onClick = viewModel::runOfflineAnimationTest
                                                    )
                                                }
                                                Spacer(modifier = Modifier.height(8.dp))
                                                LiveVoiceBanner(
                                                    uiState = uiState,
                                                    onRetry = onToggleVoice,
                                                    onSendVoiceNow = viewModel::flushVoiceCaptureNow,
                                                    onInterrupt = viewModel::interruptYhwach,
                                                    onGrantContacts = {
                                                        contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                                    }
                                                )
                                            }

                                            Column(
                                                modifier = Modifier
                                                    .width(256.dp)
                                                    .fillMaxHeight()
                                                    .verticalScroll(rememberScrollState()),
                                                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
                                            ) {
                                                QuickActionsCard(
                                                    onAskAnything = onAskAnything,
                                                    onSetTask = onSetTask,
                                                    onExplainSomething = onExplainSomething,
                                                    onSummonCompanion = onSummonCompanion,
                                                    onJustTalk = onJustTalk
                                                )
                                                MyPersonalityCard()
                                            }
                                        }
                                    }

                                    YhwachSection.CHAT -> YhwachChatSection(uiState = uiState)
                                    YhwachSection.TASKS -> YhwachTasksSection(
                                        uiState = uiState,
                                        onAddTask = viewModel::addTask,
                                        onToggleTask = viewModel::toggleTask,
                                        onDeleteTask = viewModel::deleteTask
                                    )
                                    YhwachSection.COMPANION -> YhwachCompanionSection(
                                        uiState = uiState,
                                        mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                                        onToggleVoice = onToggleVoice,
                                        onToggleMute = viewModel::toggleMute,
                                        onInterrupt = viewModel::interruptYhwach,
                                        onTestSpeaker = viewModel::runSpeakerDiagnosticTest
                                    )
                                    YhwachSection.SETTINGS -> YhwachSettingsSection(
                                        uiState = uiState,
                                        onUpdateApiMode = viewModel::updateApiMode,
                                        onUpdateVoiceMode = viewModel::updateVoiceMode,
                                        onSaveCustomApiKey = viewModel::saveCustomApiKey,
                                        onClearCustomApiKey = viewModel::clearCustomApiKey,
                                        onTestCustomApiKey = viewModel::testCustomApiKey,
                                        onSelectLiveModel = viewModel::selectLiveModel,
                                        onSelectTextModel = viewModel::selectTextModel,
                                        onSelectVoiceName = viewModel::selectVoiceName,
                                        onTestSpeaker = viewModel::runSpeakerDiagnosticTest,
                                        onToggleMute = viewModel::toggleMute,
                                        onGrantContacts = {
                                            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                        },
                                        onClearLogs = viewModel::clearDiagnosticLogs
                                    )
                                    YhwachSection.ABOUT -> YhwachAboutSection()
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            YhwachBottomInputBar(
                                uiState = uiState,
                                mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                                micLevelFlow = viewModel.micLevelFlow,
                                onDraftChange = viewModel::updateInputDraft,
                                onSendMessage = {
                                    viewModel.sendTypedMessage(
                                        openChatAfterSend = uiState.currentSection == YhwachSection.HOME && !uiState.isSessionActive
                                    )
                                },
                                onToggleVoice = onToggleVoice
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        MobileYhwachTopBar(
                            uiState = uiState,
                            mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                            onOpenMenu = { coroutineScope.launch { drawerState.open() } },
                            onOpenSettings = { viewModel.selectSection(YhwachSection.SETTINGS) }
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        YhwachErrorBanner(
                            errorMessage = uiState.errorMessage,
                            onDismiss = viewModel::dismissError,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            when (uiState.currentSection) {
                                YhwachSection.HOME -> {
                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.Bottom,
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Spacer(modifier = Modifier.weight(1f))

                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            TestVoiceButton(
                                                isSpeaking = uiState.assistantState == AssistantState.SPEAKING,
                                                amplitudeFlow = viewModel.mouthAmplitudeFlow,
                                                onClick = viewModel::testYhwachVoice
                                            )
                                            TestAnimationButton(
                                                isTesting = uiState.isTestingAnimation,
                                                amplitudeFlow = viewModel.mouthAmplitudeFlow,
                                                onClick = viewModel::runOfflineAnimationTest
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(8.dp))

                                        LiveVoiceBanner(
                                            uiState = uiState,
                                            onRetry = onToggleVoice,
                                            onSendVoiceNow = viewModel::flushVoiceCaptureNow,
                                            onInterrupt = viewModel::interruptYhwach,
                                            onGrantContacts = {
                                                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                            }
                                        )

                                        Spacer(modifier = Modifier.height(10.dp))

                                        MobileQuickActionsStrip(
                                            onAskAnything = onAskAnything,
                                            onSetTask = onSetTask,
                                            onExplainSomething = onExplainSomething,
                                            onSummonCompanion = onSummonCompanion,
                                            onJustTalk = onJustTalk
                                        )

                                        Spacer(modifier = Modifier.height(10.dp))

                                        MobilePersonalityStrip()
                                    }
                                }

                                YhwachSection.CHAT -> YhwachChatSection(uiState = uiState)
                                YhwachSection.TASKS -> YhwachTasksSection(
                                    uiState = uiState,
                                    onAddTask = viewModel::addTask,
                                    onToggleTask = viewModel::toggleTask,
                                    onDeleteTask = viewModel::deleteTask
                                )
                                YhwachSection.COMPANION -> YhwachCompanionSection(
                                    uiState = uiState,
                                    mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                                    onToggleVoice = onToggleVoice,
                                    onToggleMute = viewModel::toggleMute,
                                    onInterrupt = viewModel::interruptYhwach,
                                    onTestSpeaker = viewModel::runSpeakerDiagnosticTest
                                )
                                YhwachSection.SETTINGS -> YhwachSettingsSection(
                                    uiState = uiState,
                                    onUpdateApiMode = viewModel::updateApiMode,
                                    onUpdateVoiceMode = viewModel::updateVoiceMode,
                                    onSaveCustomApiKey = viewModel::saveCustomApiKey,
                                    onClearCustomApiKey = viewModel::clearCustomApiKey,
                                    onTestCustomApiKey = viewModel::testCustomApiKey,
                                    onSelectLiveModel = viewModel::selectLiveModel,
                                    onSelectTextModel = viewModel::selectTextModel,
                                    onSelectVoiceName = viewModel::selectVoiceName,
                                    onTestSpeaker = viewModel::runSpeakerDiagnosticTest,
                                    onToggleMute = viewModel::toggleMute,
                                    onGrantContacts = {
                                        contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                    },
                                    onClearLogs = viewModel::clearDiagnosticLogs
                                )
                                YhwachSection.ABOUT -> YhwachAboutSection()
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        YhwachBottomInputBar(
                            uiState = uiState,
                            mouthAmplitudeFlow = viewModel.mouthAmplitudeFlow,
                            micLevelFlow = viewModel.micLevelFlow,
                            onDraftChange = viewModel::updateInputDraft,
                            onSendMessage = {
                                viewModel.sendTypedMessage(
                                    openChatAfterSend = uiState.currentSection == YhwachSection.HOME && !uiState.isSessionActive
                                )
                            },
                            onToggleVoice = onToggleVoice
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MobileYhwachTopBar(
    uiState: ArushiUiState,
    mouthAmplitudeFlow: StateFlow<Float>,
    onOpenMenu: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val statusColor = when (uiState.assistantState) {
        AssistantState.IDLE -> OnlineEmerald
        AssistantState.CONNECTING -> ImperialGold
        AssistantState.LISTENING -> ListeningGold
        AssistantState.THINKING -> ImperialGoldBright
        AssistantState.SPEAKING -> SpeakingAmber
        AssistantState.ERROR -> ErrorCrimson
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = CircleShape,
            color = ObsidianPanel.copy(alpha = 0.85f),
            border = BorderStroke(1.dp, ImperialGoldBorder)
        ) {
            IconButton(
                onClick = onOpenMenu,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("open_menu_button")
            ) {
                Icon(Icons.Filled.Menu, contentDescription = stringResource(R.string.cd_open_menu), tint = ImperialGoldBright)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlmightyEyeEmblem(
                isActive = uiState.isSessionActive || uiState.assistantState == AssistantState.SPEAKING,
                energyFlow = mouthAmplitudeFlow,
                modifier = Modifier.size(38.dp)
            )
            Column(horizontalAlignment = Alignment.Start) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        color = ImperialGoldBright,
                        modifier = Modifier.testTag("top_yhwach_title")
                    )
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                }
                Text(stringResource(R.string.assistant_tagline), style = MaterialTheme.typography.labelSmall, color = TextMutedSilver)
            }
        }

        Surface(
            shape = CircleShape,
            color = ObsidianPanel.copy(alpha = 0.85f),
            border = BorderStroke(1.dp, ImperialGoldBorder)
        ) {
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("diagnostics_header_button")
            ) {
                Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.cd_open_diagnostics), tint = ImperialGoldBright)
            }
        }
    }
}

@Composable
private fun MobileQuickActionsStrip(
    onAskAnything: () -> Unit,
    onSetTask: () -> Unit,
    onExplainSomething: () -> Unit,
    onSummonCompanion: () -> Unit,
    onJustTalk: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.padding(start = 4.dp)) {
            Icon(Icons.Filled.Bolt, contentDescription = null, tint = ImperialGoldBright, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.quick_actions_title), style = MaterialTheme.typography.labelLarge, color = ImperialGoldBright)
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactGoldActionChip(Icons.Outlined.ChatBubbleOutline, stringResource(R.string.quick_ask_anything), "quick_ask_anything", onAskAnything)
            CompactGoldActionChip(Icons.Outlined.TaskAlt, stringResource(R.string.quick_set_task), "quick_set_task", onSetTask)
            CompactGoldActionChip(Icons.Outlined.School, stringResource(R.string.quick_explain), "quick_explain", onExplainSomething)
            CompactGoldActionChip(Icons.Outlined.Groups, stringResource(R.string.quick_summon_companion), "quick_summon_companion", onSummonCompanion)
            CompactGoldActionChip(Icons.Outlined.StarOutline, stringResource(R.string.quick_just_talk), "quick_just_talk", onJustTalk)
        }
    }
}

@Composable
private fun CompactGoldActionChip(icon: ImageVector, label: String, testTag: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianGlassCard,
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(icon, contentDescription = null, tint = ImperialGoldBright, modifier = Modifier.size(17.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = TextWarmWhite, maxLines = 1)
        }
    }
}

@Composable
private fun MobilePersonalityStrip() {
    val traits = listOf(
        stringResource(R.string.trait_cold_calculative),
        stringResource(R.string.trait_all_knowing),
        stringResource(R.string.trait_dominant_support),
        stringResource(R.string.trait_always_with_you)
    )
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ObsidianGlassCard.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, ImperialGoldBorder),
        modifier = Modifier.fillMaxWidth().testTag("personality_card")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.personality_title), style = MaterialTheme.typography.labelLarge, color = ImperialGoldBright)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                    Text("✓ ${traits[0]}", style = MaterialTheme.typography.labelSmall, color = TextGoldLight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("✓ ${traits[1]}", style = MaterialTheme.typography.labelSmall, color = TextGoldLight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                    Text("✓ ${traits[2]}", style = MaterialTheme.typography.labelSmall, color = TextGoldLight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("✓ ${traits[3]}", style = MaterialTheme.typography.labelSmall, color = TextGoldLight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun LiveVoiceBanner(
    uiState: ArushiUiState,
    onRetry: () -> Unit,
    onSendVoiceNow: () -> Unit,
    onInterrupt: () -> Unit,
    onGrantContacts: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        val showVoiceStatus = uiState.isSessionActive ||
            uiState.assistantState == AssistantState.CONNECTING ||
            uiState.assistantState == AssistantState.THINKING ||
            uiState.assistantState == AssistantState.SPEAKING ||
            uiState.liveCaption.isNotBlank()

        AnimatedVisibility(visible = showVoiceStatus, enter = fadeIn(), exit = fadeOut()) {
            val borderTint = when (uiState.assistantState) {
                AssistantState.ERROR -> ErrorCrimson
                AssistantState.SPEAKING -> SpeakingAmber
                AssistantState.LISTENING -> if (uiState.isSpeechDetected) OnlineEmerald else ListeningGold
                else -> ImperialGoldBright
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = ObsidianPanel.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, borderTint.copy(alpha = 0.8f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (uiState.assistantState == AssistantState.THINKING || uiState.assistantState == AssistantState.CONNECTING) {
                            CircularProgressIndicator(color = borderTint, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                        }
                        Text(
                            text = when (uiState.assistantState) {
                                AssistantState.IDLE -> "Yhwach"
                                AssistantState.CONNECTING -> stringResource(R.string.state_connecting)
                                AssistantState.LISTENING -> when {
                                    uiState.isMicMuted -> stringResource(R.string.muted_badge)
                                    uiState.isSpeechDetected -> stringResource(R.string.state_hearing_speech)
                                    else -> "Listening — speak now…"
                                }
                                AssistantState.THINKING -> stringResource(R.string.state_thinking)
                                AssistantState.SPEAKING -> stringResource(R.string.state_speaking)
                                AssistantState.ERROR -> stringResource(R.string.state_error)
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = borderTint,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("assistant_state_text")
                        )
                    }

                    if (uiState.liveCaption.isNotBlank()) {
                        Text(
                            text = uiState.liveCaption,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextWarmWhite,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Instant "Send Now" pill during Smart Voice listening (great for noisy rooms!)
                    if (uiState.assistantState == AssistantState.LISTENING &&
                        uiState.apiConfig.voiceMode == VoiceEngineMode.SMART_VOICE_FAST &&
                        !uiState.isMicMuted
                    ) {
                        FilledTonalButton(
                            onClick = onSendVoiceNow,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = ObsidianElevated,
                                contentColor = ImperialGoldBright
                            ),
                            modifier = Modifier.testTag("send_voice_now_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_send_voice_now))
                        }
                    }

                    if (uiState.assistantState == AssistantState.SPEAKING) {
                        FilledTonalButton(
                            onClick = onInterrupt,
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = CrimsonCloak, contentColor = TextWarmWhite),
                            modifier = Modifier.testTag("interrupt_button")
                        ) {
                            Icon(Icons.Filled.StopCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_interrupt))
                        }
                    }

                    if (uiState.assistantState == AssistantState.ERROR) {
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.buttonColors(containerColor = ImperialGold, contentColor = ObsidianVoid),
                            modifier = Modifier.testTag("retry_connection_button")
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = uiState.actionFeedback != null, enter = fadeIn(), exit = fadeOut()) {
            uiState.actionFeedback?.let { feedback ->
                val accent = if (feedback.success) OnlineEmerald else ImperialGoldBright
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = ObsidianPanel.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
                    modifier = Modifier.testTag("device_action_feedback_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.GraphicEq, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                        Text(feedback.summary, style = MaterialTheme.typography.labelLarge, color = TextWarmWhite)
                    }
                }
            }
        }

        AnimatedVisibility(visible = uiState.needsContactsPermission) {
            FilledTonalButton(
                onClick = onGrantContacts,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = ObsidianElevated, contentColor = ImperialGoldBright),
                modifier = Modifier.testTag("grant_contacts_button")
            ) {
                Icon(Icons.Filled.Call, contentDescription = stringResource(R.string.cd_grant_contacts), modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_grant_contacts))
            }
        }
    }
}

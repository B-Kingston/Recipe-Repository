@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.reciperepository.app.ui.onboarding

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.ClaudeSignIn
import com.reciperepository.app.ai.flow.CodexSignIn
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.PlateGlyph
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.settings.SecretField
import com.reciperepository.app.ui.settings.SecretInputs
import com.reciperepository.app.ui.settings.StatusChip
import com.reciperepository.app.ui.settings.SubmitButton
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.delay

/** Full-screen entry for first-run onboarding; exits by finishing the gate's view. */
@Composable
fun AiOnboardingRoute(
    mode: OnboardingMode,
    onOpenUrl: (String) -> Unit,
    onExit: (OnboardingExit) -> Unit,
) {
    val viewModel = appViewModel(key = "ai-onboarding-${mode.name}") { container, _ ->
        OnboardingViewModel(container.aiSetup, container.settings, mode)
    }
    OnboardingRoute(viewModel = viewModel, onOpenUrl = onOpenUrl, onExit = onExit)
}

/** The onboarding actions passed down from the route, kept tiny and previewable. */
internal class OnboardingActions(
    val onOpenUrl: (String) -> Unit = {},
    val onGetStarted: () -> Unit = {},
    val onSelectProvider: (OnboardingProvider) -> Unit = {},
    val onContinue: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onSkip: () -> Unit = {},
    val onRetryLoad: () -> Unit = {},
    val onRetryCodex: () -> Unit = {},
    val onRestartClaude: () -> Unit = {},
    val onConnectClaude: () -> Unit = {},
    val onSelectPreset: (String) -> Unit = {},
    val onUpdateBaseUrl: (String) -> Unit = {},
    val onUpdateModel: (String) -> Unit = {},
    val onConnectApi: () -> Unit = {},
    val onSetUpAnother: () -> Unit = {},
    val onFinish: () -> Unit = {},
)

@Composable
internal fun OnboardingRoute(
    viewModel: OnboardingViewModel,
    onOpenUrl: (String) -> Unit = {},
    onExit: (OnboardingExit) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, onOpenUrl) {
        OnboardingActions(
            onOpenUrl = onOpenUrl,
            onGetStarted = viewModel::getStarted,
            onSelectProvider = viewModel::selectProvider,
            onContinue = viewModel::continueFromProvider,
            onBack = viewModel::back,
            onSkip = viewModel::skip,
            onRetryLoad = viewModel::retryLoad,
            onRetryCodex = viewModel::startCodexSignIn,
            onRestartClaude = viewModel::startClaudeSignIn,
            onConnectClaude = viewModel::connectClaude,
            onSelectPreset = viewModel::selectApiPreset,
            onUpdateBaseUrl = viewModel::updateApiBaseUrl,
            onUpdateModel = viewModel::updateApiModel,
            onConnectApi = viewModel::connectApi,
            onSetUpAnother = viewModel::setUpAnotherProvider,
            onFinish = viewModel::finish,
        )
    }
    val exit = state.exit
    LaunchedEffect(exit) {
        if (exit != null) {
            onExit(exit)
            viewModel.exitHandled()
        }
    }
    OnboardingScreen(state = state, actions = actions, secrets = viewModel.secrets)
}

/** The guided AI setup screen: speckled enamel ground, one warm tray, progressive steps. */
@Composable
internal fun OnboardingScreen(
    state: OnboardingUiState,
    actions: OnboardingActions,
    secrets: SecretInputs = remember { SecretInputs() },
    modifier: Modifier = Modifier,
) {
    val ready = !state.loading && state.loadError == null
    val interceptBack = ready && when (state.step) {
        OnboardingStep.Welcome -> false
        OnboardingStep.Provider -> state.mode == OnboardingMode.FirstRun
        OnboardingStep.Connect, OnboardingStep.Done -> true
    }
    BackHandler(enabled = interceptBack) {
        when (state.step) {
            OnboardingStep.Done -> actions.onFinish()
            OnboardingStep.Connect, OnboardingStep.Provider -> actions.onBack()
            OnboardingStep.Welcome -> Unit
        }
    }
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .speckleBackground(),
        ) {
            // Two panes from the expanded breakpoint; phones and portrait tablets get one centred tray.
            val wide = maxWidth >= 840.dp
            val gutter = if (maxWidth >= 600.dp) 24.dp else 16.dp
            when {
                state.loading -> LoadingState(
                    modifier = Modifier.align(Alignment.Center),
                    label = stringResource(R.string.onboarding_loading),
                )
                state.loadError != null -> ErrorState(
                    message = state.loadError,
                    onRetry = actions.onRetryLoad,
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = gutter, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = if (wide) 1040.dp else 560.dp)
                            .fillMaxWidth(),
                    ) {
                        OnboardingHeader(state = state, actions = actions)
                        Spacer(Modifier.height(if (wide) 20.dp else 12.dp))
                        if (wide) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(32.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                OnboardingAside(modifier = Modifier.weight(0.85f))
                                OnboardingCard(
                                    state = state,
                                    secrets = secrets,
                                    actions = actions,
                                    showBrandPlate = false,
                                    modifier = Modifier.weight(1.15f),
                                )
                            }
                        } else {
                            OnboardingCard(
                                state = state,
                                secrets = secrets,
                                actions = actions,
                                showBrandPlate = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingHeader(state: OnboardingUiState, actions: OnboardingActions) {
    val showBack = when (state.step) {
        OnboardingStep.Connect, OnboardingStep.Provider -> true
        OnboardingStep.Welcome, OnboardingStep.Done -> false
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showBack) {
            IconButton(
                onClick = {
                    if (state.step == OnboardingStep.Provider && state.mode == OnboardingMode.Reopen) {
                        // Reopened from Settings: the first Provider step's back closes the guide.
                        actions.onSkip()
                    } else {
                        actions.onBack()
                    }
                },
                modifier = Modifier.testTag("onboarding-back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.onboarding_back),
                )
            }
        } else {
            Spacer(Modifier.size(48.dp))
        }
        StepProgress(
            step = state.step.ordinal + 1,
            total = OnboardingStep.entries.size,
            modifier = Modifier.weight(1f),
        )
        if (state.mode == OnboardingMode.FirstRun && state.step != OnboardingStep.Done) {
            TextButton(
                onClick = actions.onSkip,
                modifier = Modifier.testTag("onboarding-skip"),
            ) {
                Text(stringResource(R.string.onboarding_skip))
            }
        } else {
            Spacer(Modifier.width(48.dp))
        }
    }
}

@Composable
private fun StepProgress(step: Int, total: Int, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.onboarding_step_progress, step, total)
    Row(
        modifier = modifier
            .clearAndSetSemantics { contentDescription = description }
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (index in 1..total) {
            val color by animateColorAsState(
                targetValue = if (index <= step) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                label = "onboarding progress",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun OnboardingAside(modifier: Modifier = Modifier) {
    val brand = stringResource(R.string.app_name)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PlateGlyph(title = brand, plateName = brand, size = 170.dp, contentDescription = null)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.onboarding_brand_eyebrow),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.onboarding_brand_title),
                style = MaterialTheme.typography.headlineLarge,
            )
            Text(
                text = stringResource(R.string.onboarding_brand_note),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.onboarding_brand_private),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OnboardingCard(
    state: OnboardingUiState,
    secrets: SecretInputs,
    actions: OnboardingActions,
    showBrandPlate: Boolean,
    modifier: Modifier = Modifier,
) {
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        AnimatedContent(
            targetState = state,
            contentKey = { it.step },
            transitionSpec = {
                val forward = targetState.step.ordinal > initialState.step.ordinal
                val direction = if (forward) 1 else -1
                (slideInHorizontally(spatial) { width -> direction * width / 12 } + fadeIn(effects))
                    .togetherWith(
                        slideOutHorizontally(spatial) { width -> -direction * width / 12 } + fadeOut(effects),
                    )
            },
            label = "onboarding-step",
        ) { frame ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(if (showBrandPlate) 20.dp else 24.dp),
            ) {
                when (frame.step) {
                    OnboardingStep.Welcome -> WelcomeStep(frame, actions, showBrandPlate)
                    OnboardingStep.Provider -> ProviderStep(frame, actions)
                    OnboardingStep.Connect -> ConnectStep(frame, secrets, actions)
                    OnboardingStep.Done -> DoneStep(frame, actions)
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep(
    state: OnboardingUiState,
    actions: OnboardingActions,
    showBrandPlate: Boolean,
) {
    val brand = stringResource(R.string.app_name)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (showBrandPlate) {
            PlateGlyph(
                title = brand,
                plateName = brand,
                size = 128.dp,
                contentDescription = null,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        Text(
            text = stringResource(R.string.onboarding_welcome_eyebrow),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.onboarding_welcome_title),
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            text = stringResource(R.string.onboarding_welcome_deck),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FeatureRow(Icons.Filled.AutoAwesome, stringResource(R.string.onboarding_welcome_point_plan))
            FeatureRow(Icons.Filled.Forum, stringResource(R.string.onboarding_welcome_point_ask))
            FeatureRow(Icons.Outlined.Lock, stringResource(R.string.onboarding_welcome_point_private))
        }
        Button(
            onClick = actions.onGetStarted,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("onboarding-get-started"),
        ) {
            Text(stringResource(R.string.onboarding_get_started))
        }
    }
}

@Composable
private fun FeatureRow(icon: ImageVector, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
        Text(text = text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ProviderStep(state: OnboardingUiState, actions: OnboardingActions) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = stringResource(R.string.onboarding_provider_eyebrow),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.onboarding_provider_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = stringResource(R.string.onboarding_provider_deck),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OnboardingProvider.entries.forEach { provider ->
                ProviderCard(
                    provider = provider,
                    selected = state.provider == provider,
                    connected = when (provider) {
                        OnboardingProvider.Codex -> state.codexConnected
                        OnboardingProvider.Claude -> state.claudeConnected
                        OnboardingProvider.Api -> state.apiConnected
                    },
                    onClick = { actions.onSelectProvider(provider) },
                )
            }
        }
        Button(
            onClick = actions.onContinue,
            enabled = state.provider != null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("onboarding-continue"),
        ) {
            Text(stringResource(R.string.onboarding_continue))
        }
    }
}

@Composable
private fun ProviderCard(
    provider: OnboardingProvider,
    selected: Boolean,
    connected: Boolean,
    onClick: () -> Unit,
) {
    val title = stringResource(
        when (provider) {
            OnboardingProvider.Codex -> R.string.onboarding_provider_codex_title
            OnboardingProvider.Claude -> R.string.onboarding_provider_claude_title
            OnboardingProvider.Api -> R.string.onboarding_provider_api_title
        },
    )
    val note = stringResource(
        when (provider) {
            OnboardingProvider.Codex -> R.string.onboarding_provider_codex_note
            OnboardingProvider.Claude -> R.string.onboarding_provider_claude_note
            OnboardingProvider.Api -> R.string.onboarding_provider_api_note
        },
    )
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val container by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = effects,
        label = "provider card color",
    )
    val border by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        animationSpec = effects,
        label = "provider card rim",
    )
    val badgeColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.primary
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("onboarding-provider-${provider.name.lowercase()}")
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        shape = MaterialTheme.shapes.large,
        color = container,
        border = BorderStroke(if (selected) 2.dp else 1.dp, border),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ProviderMedallion(provider = provider, selected = selected)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (connected) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = badgeColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.onboarding_connected_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeColor,
                        )
                    }
                }
            }
            RadioButton(selected = selected, onClick = null)
        }
    }
}

@Composable
private fun ProviderMedallion(
    provider: OnboardingProvider,
    selected: Boolean,
    size: Dp = 44.dp,
) {
    val icon = when (provider) {
        OnboardingProvider.Codex -> Icons.Filled.AutoAwesome
        OnboardingProvider.Claude -> Icons.Filled.Spa
        OnboardingProvider.Api -> Icons.Filled.Key
    }
    Surface(
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        modifier = Modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(size * 0.5f))
        }
    }
}

@Composable
private fun ConnectStep(
    state: OnboardingUiState,
    secrets: SecretInputs,
    actions: OnboardingActions,
) {
    val provider = state.provider ?: return
    val title = stringResource(
        when (provider) {
            OnboardingProvider.Codex -> R.string.onboarding_codex_title
            OnboardingProvider.Claude -> R.string.onboarding_claude_title
            OnboardingProvider.Api -> R.string.onboarding_api_title
        },
    )
    val deck = stringResource(
        when (provider) {
            OnboardingProvider.Codex -> R.string.onboarding_codex_deck
            OnboardingProvider.Claude -> R.string.onboarding_claude_deck
            OnboardingProvider.Api -> R.string.onboarding_api_deck
        },
    )
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            text = stringResource(R.string.onboarding_connect_eyebrow),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(text = title, style = MaterialTheme.typography.headlineSmall)
        Text(
            text = deck,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (provider) {
            OnboardingProvider.Codex -> CodexConnect(state.codex, actions)
            OnboardingProvider.Claude -> ClaudeConnect(state.claude, secrets.claudeCode, actions)
            OnboardingProvider.Api -> ApiConnect(state.api, secrets.endpointKey, actions)
        }
    }
}

@Composable
private fun CodexConnect(flow: CodexFlow, actions: OnboardingActions) {
    when (flow) {
        CodexFlow.Idle, CodexFlow.Starting -> LoadingState(
            label = stringResource(R.string.onboarding_codex_starting),
        )
        is CodexFlow.Failed -> FailureBox(
            failure = flow.failure,
            onRetry = actions.onRetryCodex,
            retryLabel = stringResource(R.string.onboarding_try_again),
        )
        is CodexFlow.Waiting -> CodexCode(signIn = flow.signIn, actions = actions)
    }
}

@Composable
private fun CodexCode(signIn: CodexSignIn, actions: OnboardingActions) {
    val context = LocalContext.current
    var copied by remember(signIn.userCode) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StepLabel(number = 1, text = stringResource(R.string.onboarding_codex_step_open))
        FilledTonalButton(
            onClick = { actions.onOpenUrl(signIn.verificationUrl) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("onboarding-codex-open"),
        ) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.onboarding_codex_open))
        }
        StepLabel(number = 2, text = stringResource(R.string.onboarding_codex_step_code))
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = signIn.userCode,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.5.sp,
                    maxLines = 1,
                )
                TextButton(
                    onClick = {
                        val clipboard: ClipboardManager = context.getSystemService(ClipboardManager::class.java)
                        clipboard.setPrimaryClip(ClipData.newPlainText("Sign-in code", signIn.userCode))
                        copied = true
                    },
                    modifier = Modifier.testTag("onboarding-codex-copy"),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (copied) R.string.onboarding_codex_copied else R.string.onboarding_codex_copy,
                        ),
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Sync,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.onboarding_codex_polling),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun ClaudeConnect(flow: ClaudeFlow, code: TextFieldState, actions: OnboardingActions) {
    val signIn = flow.signIn
    if (signIn == null) {
        val failure = flow.failure
        if (failure == null) {
            LoadingState(label = stringResource(R.string.onboarding_claude_starting))
        } else {
            FailureBox(
                failure = failure,
                onRetry = actions.onRestartClaude,
                retryLabel = stringResource(R.string.onboarding_try_again),
            )
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StepLabel(number = 1, text = stringResource(R.string.onboarding_claude_step_open))
        FilledTonalButton(
            onClick = { actions.onOpenUrl(signIn.url) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("onboarding-claude-open"),
        ) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.onboarding_claude_open))
        }
        StepLabel(number = 2, text = stringResource(R.string.onboarding_claude_step_paste))
        Text(
            text = stringResource(R.string.onboarding_claude_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SecretField(
            state = code,
            label = stringResource(R.string.onboarding_claude_code),
            modifier = Modifier.testTag("onboarding-claude-code"),
            onDone = actions.onConnectClaude,
        )
        flow.failure?.let { failure ->
            FailureBox(
                failure = failure,
                onRetry = if (failure == OnboardingFailure.ClaudeExpired) actions.onRestartClaude else null,
                retryLabel = stringResource(R.string.onboarding_claude_new_sign_in),
            )
        }
        SubmitButton(
            label = stringResource(R.string.onboarding_claude_connect),
            busy = flow.connecting,
            onClick = actions.onConnectClaude,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("onboarding-claude-connect"),
        )
    }
}

@Composable
private fun ApiConnect(api: ApiFlow, key: TextFieldState, actions: OnboardingActions) {
    val preset = ProviderPresets.byKey(api.presetKey) ?: ProviderPresets.all.first()
    val optionalKey = preset.spec == OPENAI_COMPATIBLE_SPEC
    val modelFallback = stringResource(R.string.settings_ai_model_name)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            text = stringResource(R.string.onboarding_api_provider),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProviderPresets.all.forEach { option ->
                FilterChip(
                    selected = option.key == preset.key,
                    onClick = { actions.onSelectPreset(option.key) },
                    label = { Text(option.label) },
                    modifier = Modifier.testTag("onboarding-preset-${option.key}"),
                )
            }
        }
        if (preset.custom) {
            OutlinedTextField(
                value = api.baseUrl,
                onValueChange = actions.onUpdateBaseUrl,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding-base-url"),
                label = { Text(stringResource(R.string.onboarding_api_server_url)) },
                placeholder = { Text(stringResource(R.string.onboarding_api_server_example)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                value = api.model,
                onValueChange = actions.onUpdateModel,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding-model"),
                label = { Text(stringResource(R.string.onboarding_api_model)) },
                placeholder = { Text(preset.defaultModel.ifEmpty { modelFallback }) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            )
        }
        SecretField(
            state = key,
            label = stringResource(
                if (optionalKey) R.string.onboarding_api_key_optional_label else R.string.onboarding_api_key,
            ),
            modifier = Modifier.testTag("onboarding-api-key"),
            onDone = actions.onConnectApi,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.onboarding_api_key_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (optionalKey) {
                Text(
                    text = stringResource(R.string.onboarding_api_key_optional),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        api.failure?.let { FailureBox(it) }
        SubmitButton(
            label = stringResource(R.string.onboarding_api_connect),
            busy = api.busy,
            onClick = actions.onConnectApi,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("onboarding-api-connect"),
        )
    }
}

@Composable
private fun DoneStep(state: OnboardingUiState, actions: OnboardingActions) {
    val connected = state.connected
    val provider = connected?.provider ?: state.provider ?: OnboardingProvider.Codex
    val providerLabel = when (provider) {
        OnboardingProvider.Codex -> stringResource(R.string.onboarding_provider_codex_title)
        OnboardingProvider.Claude -> stringResource(R.string.onboarding_provider_claude_title)
        OnboardingProvider.Api -> connected?.name?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.onboarding_provider_api_title)
    }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val badgeScale by animateFloatAsState(
        targetValue = if (shown) 1f else 0.7f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "connected badge",
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .size(88.dp)
                .graphicsLayer {
                    scaleX = badgeScale
                    scaleY = badgeScale
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(44.dp))
            }
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.onboarding_done_eyebrow),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.onboarding_done_title),
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.onboarding_done_deck, providerLabel),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ProviderMedallion(provider = provider, selected = true, size = 36.dp)
                    Text(
                        text = providerLabel,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    StatusChip(
                        text = stringResource(R.string.onboarding_connected_badge),
                        connected = true,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DoneNextRow(Icons.Filled.AutoAwesome, stringResource(R.string.onboarding_done_next_add))
                DoneNextRow(Icons.Filled.Forum, stringResource(R.string.onboarding_done_next_chat))
                DoneNextRow(Icons.Filled.Settings, stringResource(R.string.onboarding_done_next_settings))
            }
        }
        Button(
            onClick = actions.onFinish,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("onboarding-finish"),
        ) {
            Text(
                stringResource(
                    if (state.mode == OnboardingMode.FirstRun) {
                        R.string.onboarding_done_finish
                    } else {
                        R.string.onboarding_done_finish_reopen
                    },
                ),
            )
        }
        TextButton(
            onClick = actions.onSetUpAnother,
            modifier = Modifier.testTag("onboarding-another"),
        ) {
            Text(stringResource(R.string.onboarding_done_another))
        }
    }
}

@Composable
private fun DoneNextRow(icon: ImageVector, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StepLabel(number: Int, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(24.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = number.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
        Text(text = text, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun FailureBox(
    failure: OnboardingFailure,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = stringResource(R.string.onboarding_try_again),
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = failureText(failure),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            if (onRetry != null) {
                TextButton(
                    onClick = onRetry,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Text(retryLabel)
                }
            }
        }
    }
}

@Composable
private fun failureText(failure: OnboardingFailure): String = when (failure) {
    OnboardingFailure.CodexExpired -> stringResource(R.string.settings_error_codex_expired)
    OnboardingFailure.CodexCheckFailed -> stringResource(R.string.settings_error_codex_check_failed)
    OnboardingFailure.CodexFailed -> stringResource(R.string.settings_error_codex_failed)
    OnboardingFailure.ClaudeCodeMissing -> stringResource(R.string.settings_error_claude_code_missing)
    OnboardingFailure.ClaudeExpired -> stringResource(R.string.settings_error_claude_expired)
    is OnboardingFailure.Message -> failure.text
}

// Previews -----------------------------------------------------------------

private val previewCodex = CodexSignIn(
    deviceAuthId = "device-auth",
    userCode = "ABCD-EFGH",
    verificationUrl = "https://auth.openai.com/codex/device",
    intervalMillis = 5_000L,
    expiresAtMillis = Long.MAX_VALUE,
)

@Preview(name = "Onboarding welcome light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Onboarding welcome dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun OnboardingWelcomePreview() {
    RecipeTheme(dynamicColor = false) {
        OnboardingScreen(
            state = OnboardingUiState(loading = false, step = OnboardingStep.Welcome),
            actions = OnboardingActions(),
        )
    }
}

@Preview(name = "Onboarding provider light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(name = "Onboarding provider wide", showBackground = true, widthDp = 1100, heightDp = 800)
@Composable
private fun OnboardingProviderPreview() {
    RecipeTheme(dynamicColor = false) {
        OnboardingScreen(
            state = OnboardingUiState(
                loading = false,
                step = OnboardingStep.Provider,
                provider = OnboardingProvider.Claude,
                codexConnected = true,
            ),
            actions = OnboardingActions(),
        )
    }
}

@Preview(name = "Onboarding codex light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Onboarding codex dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun OnboardingCodexPreview() {
    RecipeTheme(dynamicColor = false) {
        OnboardingScreen(
            state = OnboardingUiState(
                loading = false,
                step = OnboardingStep.Connect,
                provider = OnboardingProvider.Codex,
                codex = CodexFlow.Waiting(previewCodex),
            ),
            actions = OnboardingActions(),
        )
    }
}

@Preview(name = "Onboarding claude light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
private fun OnboardingClaudePreview() {
    RecipeTheme(dynamicColor = false) {
        OnboardingScreen(
            state = OnboardingUiState(
                loading = false,
                step = OnboardingStep.Connect,
                provider = OnboardingProvider.Claude,
                claude = ClaudeFlow(
                    signIn = ClaudeSignIn(
                        url = "https://claude.ai/oauth/authorize?code=true",
                        verifier = "verifier",
                        expiresAtMillis = Long.MAX_VALUE,
                    ),
                ),
            ),
            actions = OnboardingActions(),
        )
    }
}

@Preview(name = "Onboarding api light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Onboarding api dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun OnboardingApiPreview() {
    RecipeTheme(dynamicColor = false) {
        OnboardingScreen(
            state = OnboardingUiState(
                loading = false,
                step = OnboardingStep.Connect,
                provider = OnboardingProvider.Api,
                api = ApiFlow(presetKey = "openrouter"),
            ),
            actions = OnboardingActions(),
        )
    }
}

@Preview(name = "Onboarding done light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Onboarding done dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun OnboardingDonePreview() {
    RecipeTheme(dynamicColor = false) {
        OnboardingScreen(
            state = OnboardingUiState(
                loading = false,
                step = OnboardingStep.Done,
                provider = OnboardingProvider.Api,
                connected = ConnectedProvider(OnboardingProvider.Api, "OpenRouter"),
                apiConnected = true,
            ),
            actions = OnboardingActions(),
        )
    }
}

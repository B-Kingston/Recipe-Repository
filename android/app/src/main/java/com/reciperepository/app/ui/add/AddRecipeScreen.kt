package com.reciperepository.app.ui.add

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.domain.PromptRoute
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.media.importer.ImportOptions
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.navPillContentBottom
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.theme.RecipeTheme

/** The card's user actions, passed down from the route. */
internal class AddActions(
    val onPromptChange: (String) -> Unit = {},
    val onRemoveLink: (DetectedLink) -> Unit = {},
    val onOptionsChange: (ImportOptions) -> Unit = {},
    val onSubmit: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onRunInBackground: () -> Unit = {},
)

/** The Add recipe card: nav entry, effects, and progress notifications. */
@Composable
fun AddRecipeScreen(
    sharedText: String?,
    onBack: () -> Unit,
    onOpenDraft: (String) -> Unit = {},
    onOpenImport: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onRunInBackground: () -> Unit = onBack,
) {
    val viewModel = appViewModel { container, handle ->
        AddRecipeViewModel(
            sharedText = sharedText,
            jobs = container.generationJobs,
            cleaner = container.mediaCleaner,
            importer = container.videoImporter,
            savedState = handle,
        )
    }
    AddRoute(viewModel, onBack, onOpenDraft, onOpenImport, onOpenSettings, onRunInBackground)
}

@Composable
internal fun AddRoute(
    viewModel: AddRecipeViewModel,
    onBack: () -> Unit,
    onOpenDraft: (String) -> Unit = {},
    onOpenImport: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onRunInBackground: () -> Unit = onBack,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val askForNotifications = rememberNotificationsAsk()
    LaunchedEffect(state.destination) {
        when (val destination = state.destination) {
            is AddDestination.Draft -> {
                onOpenDraft(destination.draftId)
                viewModel.destinationHandled()
            }

            is AddDestination.Import -> {
                onOpenImport(destination.runId)
                viewModel.destinationHandled()
            }

            null -> Unit
        }
    }
    AddContent(
        state = state,
        actions = AddActions(
            onPromptChange = viewModel::setPrompt,
            onRemoveLink = viewModel::removeLink,
            onOptionsChange = viewModel::setOptions,
            onSubmit = {
                askForNotifications()
                viewModel.submit()
            },
            onCancel = onBack,
            onOpenSettings = onOpenSettings,
            onRunInBackground = onRunInBackground,
        ),
    )
}

@Composable
internal fun AddContent(
    state: AddUiState,
    actions: AddActions,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        // The card scrolls under the navigation bar and the nav pill; the column pads its end.
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .speckleBackground(),
        ) {
            val wide = maxWidth >= 600.dp
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = 780.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = if (wide) 24.dp else 16.dp,
                        end = if (wide) 24.dp else 16.dp,
                        top = 24.dp,
                        bottom = 24.dp + navPillContentBottom(),
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AddCard(state, actions)
            }
        }
    }
}

@Composable
private fun AddCard(state: AddUiState, actions: AddActions) {
    val enabled = state.work == AddWork.Idle && state.destination == null
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.add_eyebrow),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.add_title),
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                text = stringResource(R.string.add_guidance),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            state.error?.let { ErrorNotice(it, actions.onOpenSettings) }
            PromptField(state, enabled, actions.onPromptChange)
            if (state.links.isNotEmpty()) {
                LinkChips(state.links, enabled, actions.onRemoveLink)
            }
            if (state.route !is PromptRoute.Research) {
                VideoOptions(state, enabled, actions.onOptionsChange)
            }
            when (state.work) {
                AddWork.Idle -> Unit
                AddWork.Researching -> {
                    LoadingState(label = stringResource(R.string.add_busy_researching))
                    RunInBackgroundNote(actions.onRunInBackground)
                }

                AddWork.Importing -> LoadingState(label = stringResource(R.string.add_busy_starting))
            }
            CardActions(state, enabled, actions.onSubmit, actions.onCancel)
        }
    }
}

@Composable
private fun PromptField(state: AddUiState, enabled: Boolean, onPromptChange: (String) -> Unit) {
    val title = stringResource(R.string.add_title)
    OutlinedTextField(
        value = state.prompt,
        onValueChange = onPromptChange,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = title },
        enabled = enabled,
        placeholder = { Text(stringResource(R.string.add_prompt_placeholder)) },
        supportingText = { Text(stringResource(R.string.add_prompt_hint)) },
        minLines = 6,
        textStyle = MaterialTheme.typography.bodyLarge,
    )
}

@Composable
private fun LinkChips(
    links: List<DetectedLink>,
    enabled: Boolean,
    onRemoveLink: (DetectedLink) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (link in links) {
            InputChip(
                selected = false,
                onClick = { onRemoveLink(link) },
                enabled = enabled,
                label = { Text(link.label()) },
                trailingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.add_remove_link, link.word),
                    )
                },
            )
        }
    }
}

@Composable
private fun VideoOptions(
    state: AddUiState,
    enabled: Boolean,
    onOptionsChange: (ImportOptions) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val options = state.options
    Column {
        TextButton(
            onClick = { expanded = !expanded },
            enabled = enabled,
        ) {
            Text(stringResource(R.string.add_video_options))
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.add_video_legend),
                    style = MaterialTheme.typography.titleSmall,
                )
                ChannelOption(
                    checked = options.caption,
                    label = stringResource(R.string.add_caption),
                    help = stringResource(R.string.add_caption_help),
                    onCheckedChange = { onOptionsChange(options.copy(caption = it)) },
                )
                ChannelOption(
                    checked = options.speech,
                    label = stringResource(R.string.add_speech),
                    help = stringResource(R.string.add_speech_help),
                    onCheckedChange = { onOptionsChange(options.copy(speech = it)) },
                )
                ChannelOption(
                    checked = options.onScreenText,
                    label = stringResource(R.string.add_on_screen_text),
                    help = stringResource(R.string.add_on_screen_text_help),
                    onCheckedChange = { onOptionsChange(options.copy(onScreenText = it)) },
                )
                Text(
                    text = stringResource(R.string.add_channels_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.add_video_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ChannelOption(
    checked: Boolean,
    label: String,
    help: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = help,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ErrorNotice(error: AddError, onOpenSettings: () -> Unit) {
    val message = when (error) {
        is AddError.Service -> error.message
        is AddError.TooManyVideos -> stringResource(R.string.add_too_many_videos, error.count)
    }
    val needsSettings = error is AddError.Service && error.needsSettings
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (needsSettings) {
                TextButton(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Text(stringResource(R.string.add_open_settings))
                }
            }
        }
    }
}

@Composable
private fun RunInBackgroundNote(onRunInBackground: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.add_run_in_background_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onRunInBackground) {
            Text(stringResource(R.string.add_run_in_background))
        }
    }
}

@Composable
private fun CardActions(
    state: AddUiState,
    enabled: Boolean,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onCancel) {
            Text(stringResource(R.string.add_cancel))
        }
        Spacer(modifier = Modifier.weight(1f))
        Button(
            onClick = onSubmit,
            enabled = enabled && state.prompt.trimUnicode().isNotEmpty(),
        ) {
            Text(stringResource(state.submitLabel))
        }
    }
}

private val AddUiState.submitLabel: Int
    get() = when (route) {
        is PromptRoute.Video, is PromptRoute.TooManyVideos -> R.string.add_import_recipe
        PromptRoute.Research -> R.string.add_research_generate
    }

@Composable
private fun DetectedLink.label(): String = when (this) {
    is DetectedLink.Video -> stringResource(
        when {
            instagram && reel -> R.string.add_link_reel_instagram
            instagram -> R.string.add_link_video_instagram
            reel -> R.string.add_link_reel_facebook
            else -> R.string.add_link_video_facebook
        },
    )

    is DetectedLink.Page -> stringResource(R.string.add_link_page, host)
}

/** Asks once per card for notification permission on Android 13+, never blocking the work. */
@Composable
private fun rememberNotificationsAsk(): () -> Unit {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return remember(context, launcher, asked) {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !asked &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                asked = true
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

private val previewVideo = DetectedLink.Video(
    word = "https://www.instagram.com/reel/AbCdEf123/",
    key = "https://www.instagram.com/reel/AbCdEf123/",
    reel = true,
    instagram = true,
)

private val previewPage = DetectedLink.Page("https://example.com/dal", host = "example.com")

private val previewCard = AddUiState(
    prompt = "A dal for four, please",
    route = PromptRoute.Research,
)

private val previewVideoCard = AddUiState(
    prompt = "${previewVideo.word} a dal reel",
    route = PromptRoute.Video(previewVideo.key, "a dal reel"),
    links = listOf(previewVideo, previewPage),
)

private val previewErrorCard = AddUiState(
    prompt = previewVideo.word,
    route = PromptRoute.Video(previewVideo.key, ""),
    links = listOf(previewVideo),
    error = AddError.Service(
        "The video cleaner's AI provider is not connected. Choose one in Settings before importing a video.",
        needsSettings = true,
    ),
)

private val previewLoadingCard = AddUiState(
    prompt = "A dal for four, please",
    work = AddWork.Researching,
)

@Preview(name = "Add light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Add dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun AddCardPreview() {
    RecipeTheme(dynamicColor = false) {
        AddContent(state = previewCard, actions = AddActions())
    }
}

@Preview(name = "Add empty light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Add empty dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun AddEmptyPreview() {
    RecipeTheme(dynamicColor = false) {
        AddContent(state = AddUiState(), actions = AddActions())
    }
}

@Preview(name = "Add video light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Add video dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun AddVideoPreview() {
    RecipeTheme(dynamicColor = false) {
        AddContent(state = previewVideoCard, actions = AddActions())
    }
}

@Preview(name = "Add error light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Add error dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun AddErrorPreview() {
    RecipeTheme(dynamicColor = false) {
        AddContent(state = previewErrorCard, actions = AddActions())
    }
}

@Preview(name = "Add loading light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Add loading dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun AddLoadingPreview() {
    RecipeTheme(dynamicColor = false) {
        AddContent(state = previewLoadingCard, actions = AddActions())
    }
}

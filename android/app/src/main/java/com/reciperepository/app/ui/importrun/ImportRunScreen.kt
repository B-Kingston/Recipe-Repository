package com.reciperepository.app.ui.importrun

import android.content.ActivityNotFoundException
import android.content.res.Configuration
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.media.importer.ImportCapture
import com.reciperepository.app.media.importer.ImportChannel
import com.reciperepository.app.media.importer.ImportChannelState
import com.reciperepository.app.media.importer.ImportDetails
import com.reciperepository.app.media.importer.ImportOptions
import com.reciperepository.app.media.importer.ImportRun
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.theme.RecipeTheme

/** The import page's user actions, passed down from the route. */
internal class ImportRunActions(
    val onBack: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onReviewDraft: (String) -> Unit = {},
    val onImportAnother: () -> Unit = {},
    val onOpenSource: (String) -> Unit = {},
    val onRunInBackground: () -> Unit = {},
)

/** The video import's page: the run as it was, is, and ended. */
@Composable
fun ImportRunScreen(
    runId: String,
    onBack: () -> Unit,
    onReviewDraft: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onImportAnother: () -> Unit = {},
    onRunInBackground: () -> Unit = onBack,
) {
    val viewModel = appViewModel(key = "importrun-$runId") { container, _ ->
        ImportRunViewModel(runId, container.videoImporter)
    }
    ImportRunRoute(viewModel, onBack, onReviewDraft, onOpenSettings, onImportAnother, onRunInBackground)
}

@Composable
internal fun ImportRunRoute(
    viewModel: ImportRunViewModel,
    onBack: () -> Unit,
    onReviewDraft: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onImportAnother: () -> Unit = {},
    onRunInBackground: () -> Unit = onBack,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val notice = (state as? ImportRunUiState.Content)?.notice
    LaunchedEffect(notice) {
        if (notice != null) {
            snackbar.showSnackbar(notice)
            viewModel.noticeShown()
        }
    }
    val context = LocalContext.current
    ImportRunContent(
        state = state,
        actions = ImportRunActions(
            onBack = onBack,
            onRetry = viewModel::retry,
            onOpenSettings = onOpenSettings,
            onReviewDraft = onReviewDraft,
            onImportAnother = onImportAnother,
            onOpenSource = { url ->
                try {
                    CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
                } catch (_: ActivityNotFoundException) {
                    // No browser handles the link; the URL stays readable as text.
                }
            },
            onRunInBackground = onRunInBackground,
        ),
        snackbarHostState = snackbar,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportRunContent(
    state: ImportRunUiState,
    actions: ImportRunActions,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val header = when (state) {
        ImportRunUiState.Loading -> ImportHeader.Running
        is ImportRunUiState.Unavailable -> ImportHeader.Stopped
        is ImportRunUiState.Content -> state.run.header()
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = stringResource(header.labelRes),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.importrun_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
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
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        horizontal = if (wide) 24.dp else 16.dp,
                        vertical = 24.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (state) {
                    ImportRunUiState.Loading -> LoadingState()
                    is ImportRunUiState.Unavailable ->
                        Unavailable(state.message, actions.onBack)

                    is ImportRunUiState.Content -> RunBody(state.run, actions)
                }
            }
        }
    }
}

@Composable
private fun Unavailable(message: String, onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onBack) {
            Text(stringResource(R.string.importrun_back))
        }
    }
}

@Composable
private fun RunBody(run: ImportRun, actions: ImportRunActions) {
    Text(
        text = stringResource(R.string.importrun_eyebrow),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
    TextButton(onClick = { actions.onOpenSource(run.sourceUrl) }) {
        Text(
            text = run.sourceUrl,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    ProgressPanel(run, actions.onRunInBackground)
    FoundPanel(run)
    if (run.warnings.isNotEmpty()) WarningList(run.warnings)
    when {
        run.draftId != null -> ReadyActions(run.draftId, actions.onReviewDraft)
        run.status == ImportStatus.Failed -> FailedActions(run, actions)
    }
    TechnicalDetails(run)
    TextButton(onClick = actions.onImportAnother) {
        Text(stringResource(R.string.importrun_import_another))
    }
}

@Composable
private fun ProgressPanel(run: ImportRun, onRunInBackground: () -> Unit) {
    val steps = run.stageSteps()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.importrun_progress),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(run.progressWord().labelRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ProgressTrack(steps)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                STAGE_LABELS.forEachIndexed { index, label ->
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = (index + 1).toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(label),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            text = stringResource(steps[index].labelRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (run.status == ImportStatus.Running) {
                Text(
                    text = stringResource(R.string.importrun_run_in_background_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onRunInBackground) {
                    Text(stringResource(R.string.importrun_run_in_background))
                }
            }
        }
    }
}

@Composable
private fun ProgressTrack(steps: List<ImportStep>) {
    val label = stringResource(R.string.importrun_progress_label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = steps.count { it == ImportStep.Done }.toFloat(),
                    range = 0f..steps.size.toFloat(),
                )
            },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (step in steps) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(8.dp)
                    .clip(CircleShape)
                    .background(step.color()),
            )
        }
    }
}

@Composable
private fun ImportStep.color(): Color = when (this) {
    ImportStep.Done -> MaterialTheme.colorScheme.primary
    ImportStep.Working -> MaterialTheme.colorScheme.primaryContainer
    ImportStep.Waiting -> MaterialTheme.colorScheme.surfaceContainerHighest
}

@Composable
private fun FoundPanel(run: ImportRun) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.importrun_found_title))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                ChannelRow(stringResource(R.string.importrun_caption), run.caption)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChannelRow(stringResource(R.string.importrun_speech), run.speech)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChannelRow(stringResource(R.string.importrun_on_screen_text), run.onScreenText)
            }
        }
    }
}

@Composable
private fun ChannelRow(label: String, channel: ImportChannel) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.titleSmall)
            Text(
                text = channel.detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(channel.state.labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = when (channel.state) {
                ImportChannelState.Found -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@Composable
private fun WarningList(warnings: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.importrun_warnings),
            style = MaterialTheme.typography.titleSmall,
        )
        for (warning in warnings) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "•", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FailedActions(run: ImportRun, actions: ImportRunActions) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = run.errorMessage,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = actions.onRetry) {
                    Text(stringResource(R.string.importrun_try_again))
                }
                if (run.needsSettings) {
                    TextButton(
                        onClick = actions.onOpenSettings,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Text(stringResource(R.string.importrun_open_settings))
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadyActions(draftId: String, onReviewDraft: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = { onReviewDraft(draftId) }) {
            Text(stringResource(R.string.importrun_review_recipe))
        }
        Text(
            text = stringResource(R.string.importrun_ready_copy),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val STAGE_LABELS = listOf(
    R.string.importrun_stage_watch,
    R.string.importrun_stage_pick,
    R.string.importrun_stage_write,
)

private val ImportHeader.labelRes: Int
    get() = when (this) {
        ImportHeader.Running -> R.string.importrun_header_running
        ImportHeader.Ready -> R.string.importrun_header_ready
        ImportHeader.Stopped -> R.string.importrun_header_stopped
    }

private val ImportProgressWord.labelRes: Int
    get() = when (this) {
        ImportProgressWord.Watching -> R.string.importrun_status_watching
        ImportProgressWord.Cleaning -> R.string.importrun_status_cleaning
        ImportProgressWord.Drafting -> R.string.importrun_status_drafting
        ImportProgressWord.Ready -> R.string.importrun_status_ready
        ImportProgressWord.Stopped -> R.string.importrun_status_stopped
    }

private val ImportStep.labelRes: Int
    get() = when (this) {
        ImportStep.Waiting -> R.string.importrun_step_waiting
        ImportStep.Working -> R.string.importrun_step_working
        ImportStep.Done -> R.string.importrun_step_done
    }

private val ImportChannelState.labelRes: Int
    get() = when (this) {
        ImportChannelState.Waiting -> R.string.importrun_state_waiting
        ImportChannelState.Found -> R.string.importrun_state_found
        ImportChannelState.None -> R.string.importrun_state_none
        ImportChannelState.Skipped -> R.string.importrun_state_skipped
    }

private fun previewRun(
    stage: ImportStage,
    status: ImportStatus,
    draftId: String? = null,
    error: String = "",
    needsSettings: Boolean = false,
): ImportRun = ImportRun(
    id = "run-1",
    sourceUrl = "https://www.instagram.com/reel/AbCdEf123/",
    notes = "",
    options = ImportOptions(),
    stage = stage,
    status = status,
    caption = ImportChannel(ImportChannelState.Found, "42 words"),
    speech = ImportChannel(ImportChannelState.Found, "120 words"),
    onScreenText = ImportChannel(ImportChannelState.Found, "3 cards"),
    errorMessage = error,
    needsSettings = needsSettings,
    warnings = listOf("The first 300 seconds are read."),
    details = ImportDetails(
        title = "Dal",
        description = "red lentils and cumin",
        durationSeconds = 42,
        transcript = "Warm the ghee Add the dal",
        captures = listOf(ImportCapture(1, "1 cup red lentils", "1 cup red lentils")),
        cleanedRecipeText = "Dish: Dal",
    ),
    draftId = draftId,
    createdAt = "2026-12-06T09:00:00Z",
    updatedAt = "2026-12-06T09:01:00Z",
)

@Preview(name = "Import run light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Import run dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun ImportRunPreview() {
    RecipeTheme(dynamicColor = false) {
        ImportRunContent(
            state = ImportRunUiState.Content(previewRun(ImportStage.Clean, ImportStatus.Running)),
            actions = ImportRunActions(),
        )
    }
}

@Preview(name = "Import stopped light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Import stopped dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun ImportRunFailedPreview() {
    RecipeTheme(dynamicColor = false) {
        ImportRunContent(
            state = ImportRunUiState.Content(
                previewRun(
                    ImportStage.Clean,
                    ImportStatus.Failed,
                    error = "The video cleaner's AI provider is not connected.",
                    needsSettings = true,
                ),
            ),
            actions = ImportRunActions(),
        )
    }
}

@Preview(name = "Import ready light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Import ready dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun ImportRunReadyPreview() {
    RecipeTheme(dynamicColor = false) {
        ImportRunContent(
            state = ImportRunUiState.Content(
                previewRun(ImportStage.Generate, ImportStatus.Done, draftId = "draft-1"),
            ),
            actions = ImportRunActions(),
        )
    }
}

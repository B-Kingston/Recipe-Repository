package com.reciperepository.app.ui.draft

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.GeneratedStep
import com.reciperepository.app.domain.Ingredient
import com.reciperepository.app.domain.IngredientUse
import com.reciperepository.app.domain.Source
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.media.evidence.OcrSnippet
import com.reciperepository.app.media.evidence.TranscriptSegment
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ConfirmDialog
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.RecipeHero
import com.reciperepository.app.ui.components.SourceChips
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.rememberOpenUrl
import com.reciperepository.app.ui.theme.RecipeTheme
import java.io.File

/** Everything the draft review's buttons do; the route wires them to the ViewModel. */
internal class DraftActions(
    val onBack: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onRequestDiscard: () -> Unit = {},
    val onConfirmDiscard: () -> Unit = {},
    val onDismissDiscard: () -> Unit = {},
    val onSelectCandidate: (Int) -> Unit = {},
    val onInstructionChange: (String) -> Unit = {},
    val onAlter: () -> Unit = {},
    val onOpenSource: (String) -> Unit = {},
    val onAddRecipe: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
)

/** Nav entry for one draft. Saving, altering, and discarding leave through the host's lambdas. */
@Composable
fun DraftScreen(
    draftId: String,
    onBack: () -> Unit,
    onSaved: (recipeId: String) -> Unit = {},
    onAltered: (newDraftId: String) -> Unit = {},
    onAddRecipe: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val viewModel = appViewModel<DraftViewModel>(key = "draft-$draftId") { container, _ ->
        DraftViewModel(
            draftId = draftId,
            drafts = container.drafts,
            images = container.images,
            jobs = container.generationJobs,
        )
    }
    DraftRoute(
        viewModel = viewModel,
        onBack = onBack,
        onSaved = onSaved,
        onAltered = onAltered,
        onAddRecipe = onAddRecipe,
        onOpenSettings = onOpenSettings,
    )
}

@Composable
internal fun DraftRoute(
    viewModel: DraftViewModel,
    onBack: () -> Unit,
    onSaved: (recipeId: String) -> Unit = {},
    onAltered: (newDraftId: String) -> Unit = {},
    onAddRecipe: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val openUrl = rememberOpenUrl()
    val snackbar = remember { SnackbarHostState() }
    val notice = (state as? DraftUiState.Ready)?.notice
    LaunchedEffect(notice) {
        if (notice != null) {
            snackbar.showSnackbar(notice)
            viewModel.noticeShown()
        }
    }
    val departure = (state as? DraftUiState.Ready)?.departure
    LaunchedEffect(departure) {
        when (departure) {
            is DraftDeparture.Saved -> onSaved(departure.recipeId)
            is DraftDeparture.Altered -> onAltered(departure.draftId)
            DraftDeparture.Discarded -> onBack()
            null -> Unit
        }
    }
    DraftScreen(
        state = state,
        actions = DraftActions(
            onBack = onBack,
            onRetry = viewModel::retry,
            onSave = viewModel::save,
            onRequestDiscard = viewModel::requestDiscard,
            onConfirmDiscard = viewModel::confirmDiscard,
            onDismissDiscard = viewModel::dismissDiscard,
            onSelectCandidate = viewModel::selectCandidate,
            onInstructionChange = viewModel::updateInstruction,
            onAlter = viewModel::alter,
            onOpenSource = openUrl,
            onAddRecipe = onAddRecipe,
            onOpenSettings = onOpenSettings,
        ),
        snackbarHostState = snackbar,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DraftScreen(
    state: DraftUiState,
    actions: DraftActions,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.draft_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.draft_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
                .speckleBackground(),
        ) {
            when (state) {
                DraftUiState.Loading -> LoadingState(
                    modifier = Modifier.align(Alignment.Center),
                    label = stringResource(R.string.draft_loading),
                )

                DraftUiState.Expired -> DraftExpired(
                    onAddRecipe = actions.onAddRecipe,
                    onBack = actions.onBack,
                    modifier = Modifier.align(Alignment.Center),
                )

                is DraftUiState.Failed -> ErrorState(
                    message = state.message,
                    onRetry = actions.onRetry,
                    modifier = Modifier.align(Alignment.Center),
                )

                is DraftUiState.Ready -> DraftSheet(state = state, actions = actions)
            }
        }
    }
    val ready = state as? DraftUiState.Ready
    if (ready?.confirmDiscard == true) {
        ConfirmDialog(
            title = stringResource(R.string.draft_discard_title),
            message = stringResource(R.string.draft_discard_message),
            confirmLabel = stringResource(R.string.draft_discard_confirm),
            dismissLabel = stringResource(R.string.draft_keep),
            destructive = true,
            onConfirm = actions.onConfirmDiscard,
            onDismissRequest = actions.onDismissDiscard,
        )
    }
}

@Composable
private fun DraftSheet(state: DraftUiState.Ready, actions: DraftActions) {
    val recipe = state.draft.recipe
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = screenPadding(), vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                text = stringResource(R.string.draft_eyebrow),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            RecipeHero(
                title = recipe.title,
                description = recipe.description,
                plateName = recipe.plateName,
                servings = recipe.servings,
                prepMinutes = recipe.prepMinutes,
                cookMinutes = recipe.cookMinutes,
            )
            SourceChips(sources = state.draft.sources, onOpen = actions.onOpenSource)
            if (state.draft.candidates.isNotEmpty()) {
                DraftPhotoPicker(
                    title = recipe.title,
                    candidates = state.draft.candidates,
                    selected = state.selectedCandidate,
                    onSelect = actions.onSelectCandidate,
                )
            }
            DraftActionRow(
                state = state,
                onSave = actions.onSave,
                onDiscard = actions.onRequestDiscard,
            )
            DraftIngredients(recipe.ingredients)
            DraftMethod(recipe.steps)
            state.draft.evidence?.let { evidence ->
                DraftEvidencePanel(evidence = evidence, onOpenSource = actions.onOpenSource)
            }
            DraftAlterPanel(
                state = state,
                onInstructionChange = actions.onInstructionChange,
                onAlter = actions.onAlter,
                onOpenSettings = actions.onOpenSettings,
            )
        }
    }
}

@Composable
private fun screenPadding(): Dp =
    if (LocalConfiguration.current.screenWidthDp >= 600) 24.dp else 16.dp

private fun previewDraft(): DraftContent {
    val ingredients = listOf(
        Ingredient("red lentils", "1", "cup", false),
        Ingredient("onion", "1", "", false),
        Ingredient("coriander", "1", "handful", true),
    )
    val recipe = GeneratedRecipe(
        title = "Dal",
        plateName = "Dal",
        description = "A soft lentil pot with a burnt-onion tarka.",
        prepMinutes = 10,
        cookMinutes = 25,
        servings = 4,
        ingredients = ingredients,
        steps = listOf(
            GeneratedStep(
                text = "Simmer the lentils with the onion until soft.",
                chartLabel = "Simmer lentils",
                timerSeconds = 1200,
                ingredientUses = listOf(IngredientUse(0, "1 cup"), IngredientUse(1, "1")),
                ingredients = listOf("1 cup red lentils", "1 onion"),
            ),
            GeneratedStep(
                text = "Sizzle the coriander in oil and stir it through.",
                chartLabel = "Tarka",
                ingredientUses = listOf(IngredientUse(2, "1 handful")),
                ingredients = listOf("1 handful coriander"),
            ),
        ),
    )
    val evidence = MediaEvidence(
        sourceUrl = "https://www.instagram.com/reel/abc",
        title = "Dal reel",
        description = "red lentils, onion, a spoon of ghee",
        durationSeconds = 40,
        audioTranscript = "Warm the ghee, add the onion",
        audioSegments = listOf(TranscriptSegment(0.0, 2.0, "Warm the ghee")),
        ocr = listOf(OcrSnippet(1, "1 cup dal")),
        warnings = listOf("The caption was shorter than the audio."),
        cleanedRecipeText = "Dish: Dal\nIngredients:\n- 1 cup red lentils\nMethod:\n1. Simmer until soft.",
    )
    return DraftContent(
        recipe = recipe,
        sources = listOf(Source(title = "Dal reel", url = evidence.sourceUrl)),
        candidates = listOf(
            DraftCandidate(0, 4, File("/preview/frame-0.jpg")),
            DraftCandidate(1, 9, File("/preview/frame-1.jpg")),
        ),
        evidence = evidence,
    )
}

@Preview(name = "Draft light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Draft dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun DraftContentPreview() {
    RecipeTheme(dynamicColor = false) {
        DraftScreen(
            state = DraftUiState.Ready(draft = previewDraft(), selectedCandidate = 1),
            actions = DraftActions(),
        )
    }
}

@Preview(name = "Draft alter error light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Draft alter error dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun DraftAlterErrorPreview() {
    RecipeTheme(dynamicColor = false) {
        DraftScreen(
            state = DraftUiState.Ready(
                draft = previewDraft(),
                instruction = "Make it green",
                alterError = DraftAlterError(
                    message = "The AI service is not configured. Authorise Codex, connect your Claude subscription, or add an API endpoint from the Settings page.",
                    needsSettings = true,
                ),
            ),
            actions = DraftActions(),
        )
    }
}

@Preview(name = "Draft expired light", showBackground = true, widthDp = 390, heightDp = 700)
@Preview(
    name = "Draft expired dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 700,
)
@Composable
private fun DraftExpiredPreview() {
    RecipeTheme(dynamicColor = false) {
        DraftScreen(state = DraftUiState.Expired, actions = DraftActions())
    }
}

@Preview(name = "Draft error light", showBackground = true, widthDp = 390, heightDp = 700)
@Preview(
    name = "Draft error dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 700,
)
@Composable
private fun DraftErrorPreview() {
    RecipeTheme(dynamicColor = false) {
        DraftScreen(
            state = DraftUiState.Failed("The AI service could not prepare the recipe. Please try again."),
            actions = DraftActions(),
        )
    }
}

@Preview(name = "Draft loading light", showBackground = true, widthDp = 390, heightDp = 700)
@Preview(
    name = "Draft loading dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 700,
)
@Composable
private fun DraftLoadingPreview() {
    RecipeTheme(dynamicColor = false) {
        DraftScreen(state = DraftUiState.Loading, actions = DraftActions())
    }
}

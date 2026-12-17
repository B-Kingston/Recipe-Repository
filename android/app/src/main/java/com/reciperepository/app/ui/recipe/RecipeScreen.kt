package com.reciperepository.app.ui.recipe

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.domain.BlockLine
import com.reciperepository.app.domain.ChartStepInput
import com.reciperepository.app.domain.Scale
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.exportFileName
import com.reciperepository.app.domain.buildChart
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.openUrl
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ConfirmDialog
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.LocalNavPillClearance
import com.reciperepository.app.ui.components.RecipeHero
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.nav.sharedPlate
import com.reciperepository.app.ui.theme.RecipeTheme
import com.reciperepository.app.ui.transfer.JSON_MIME
import java.io.File

/** Everything the recipe page's buttons do; the route wires them to the ViewModel. */
internal class RecipeActions(
    val onBack: () -> Unit = {},
    val onEdit: () -> Unit = {},
    val onVersions: () -> Unit = {},
    val onNotes: () -> Unit = {},
    val onExport: () -> Unit = {},
    val onAsk: () -> Unit = {},
    val onSelectServings: (Long) -> Unit = {},
    val onShowCard: () -> Unit = {},
    val onShowChart: () -> Unit = {},
    val onStartCooking: () -> Unit = {},
    val onFocusStep: (Int) -> Unit = {},
    val onExitStep: () -> Unit = {},
    val onOpenSource: (String) -> Unit = {},
    val onPickPhoto: () -> Unit = {},
    val onTakePhoto: () -> Unit = {},
    val onRemovePhoto: () -> Unit = {},
    val onChooseThumbnail: (Int) -> Unit = {},
    val onDiscardThumbnails: () -> Unit = {},
    val onSaveFiling: (folder: String, cuisine: String) -> Unit = { _, _ -> },
    val onDelete: () -> Unit = {},
    val onRetry: () -> Unit = {},
)

/**
 * The recipe page: cook from the stored recipe, scale its amounts, manage its
 * dish photo and filing, and open the version history. Navigation needs that
 * belong to other screens are optional lambdas for the nav host.
 */
@Composable
fun RecipeScreen(
    recipeId: String,
    onBack: () -> Unit,
    /** The library card's title, shown in the hero until the recipe loads. */
    loadingTitle: String = "",
    /** The library card's dish photo file name, shown with [loadingTitle]. */
    loadingPhoto: String? = null,
    onEdit: () -> Unit = {},
    onVersions: () -> Unit = {},
    onNotes: () -> Unit = {},
    onAsk: () -> Unit = {},
    onDeleted: () -> Unit = {},
) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val viewModel = appViewModel<RecipeViewModel>(key = "recipe-$recipeId") { container, _ ->
        RecipeViewModel(
            recipes = container.recipes,
            notes = container.notes,
            images = container.images,
            resolver = resolver,
            recipeId = recipeId,
        )
    }
    val loadingHero = remember(loadingTitle, loadingPhoto) {
        loadingTitle.takeIf { it.isNotEmpty() }?.let { LoadingHero(it, loadingPhoto?.let(viewModel::photo)) }
    }
    RecipeRoute(
        viewModel = viewModel,
        recipeId = recipeId,
        loadingHero = loadingHero,
        onBack = onBack,
        onEdit = onEdit,
        onVersions = onVersions,
        onNotes = onNotes,
        onAsk = onAsk,
        onDeleted = onDeleted,
    )
}

@Composable
internal fun RecipeRoute(
    viewModel: RecipeViewModel,
    recipeId: String,
    onBack: () -> Unit,
    loadingHero: LoadingHero? = null,
    onEdit: () -> Unit = {},
    onVersions: () -> Unit = {},
    onNotes: () -> Unit = {},
    onAsk: () -> Unit = {},
    onDeleted: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val cameraUnavailable = stringResource(R.string.recipe_photo_camera_unavailable)
    val cameraFailed = stringResource(R.string.recipe_photo_camera_failed)
    val snackbar = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        viewModel.uploadPhoto(uri)
    }
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = cameraPath?.let(::File)
        cameraPath = null
        if (saved && file != null) viewModel.uploadCameraPhoto(file) else file?.delete()
    }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(JSON_MIME),
    ) { uri -> if (uri != null) viewModel.exportRecipe(uri) }
    val actions = RecipeActions(
        onBack = onBack,
        onEdit = onEdit,
        onVersions = onVersions,
        onNotes = onNotes,
        onAsk = onAsk,
        onSelectServings = viewModel::selectServings,
        onShowCard = viewModel::showCard,
        onShowChart = viewModel::showChart,
        onStartCooking = viewModel::startCooking,
        onFocusStep = viewModel::focusStep,
        onExitStep = viewModel::exitStep,
        onOpenSource = { url -> context.openUrl(url) },
        onPickPhoto = {
            picker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onTakePhoto = {
            val file = runCatching { newCameraPhotoFile(context) }.getOrNull()
            if (file == null) {
                viewModel.showMessage(cameraFailed)
            } else {
                cameraPath = file.absolutePath
                try {
                    camera.launch(
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
                    )
                } catch (error: ActivityNotFoundException) {
                    cameraPath = null
                    file.delete()
                    viewModel.showMessage(cameraUnavailable)
                } catch (error: Exception) {
                    cameraPath = null
                    file.delete()
                    viewModel.showMessage(cameraFailed)
                }
            }
        },
        onRemovePhoto = viewModel::removeThumbnail,
        onChooseThumbnail = viewModel::chooseThumbnail,
        onDiscardThumbnails = viewModel::discardThumbnails,
        onSaveFiling = viewModel::saveFiling,
        onDelete = viewModel::deleteRecipe,
        onRetry = viewModel::retry,
        onExport = {
            (state as? RecipeUiState.Ready)?.let { exporter.launch(exportFileName(it.title)) }
        },
    )
    val message = (state as? RecipeUiState.Ready)?.message
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            viewModel.dismissMessage()
        }
    }
    val deleted = state is RecipeUiState.Deleted
    LaunchedEffect(deleted) {
        if (deleted) onDeleted()
    }
    RecipeContent(
        recipeId = recipeId,
        state = state,
        actions = actions,
        snackbarHostState = snackbar,
        loadingHero = loadingHero,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecipeContent(
    recipeId: String,
    state: RecipeUiState,
    actions: RecipeActions,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    loadingHero: LoadingHero? = null,
) {
    var menuOpen by remember(recipeId) { mutableStateOf(false) }
    var confirmDelete by remember(recipeId) { mutableStateOf(false) }
    var showPhotoPrompt by remember(recipeId) { mutableStateOf(false) }
    val ready = state as? RecipeUiState.Ready
    LaunchedEffect(ready == null) {
        if (ready == null) showPhotoPrompt = false
    }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    val title = stringResource(R.string.recipe_title)
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.recipe_back),
                        )
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.recipe_more_actions),
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.recipe_edit)) },
                                onClick = {
                                    menuOpen = false
                                    actions.onEdit()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.recipe_versions)) },
                                onClick = {
                                    menuOpen = false
                                    actions.onVersions()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.recipe_notes)) },
                                onClick = {
                                    menuOpen = false
                                    actions.onNotes()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.recipe_export)) },
                                onClick = {
                                    menuOpen = false
                                    actions.onExport()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.recipe_delete),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    confirmDelete = true
                                },
                            )
                        }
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
                RecipeUiState.Loading -> if (loadingHero != null) {
                    SheetColumn {
                        RecipeHero(
                            title = loadingHero.title,
                            description = "",
                            photo = loadingHero.photo,
                            plateModifier = Modifier.sharedPlate(recipeId),
                        )
                    }
                } else {
                    LoadingState(
                        modifier = Modifier.align(Alignment.Center),
                        label = stringResource(R.string.recipe_loading),
                    )
                }

                RecipeUiState.Deleted -> LoadingState(modifier = Modifier.align(Alignment.Center))

                is RecipeUiState.Failed -> ErrorState(
                    message = state.message,
                    onRetry = actions.onRetry,
                    modifier = Modifier.align(Alignment.Center),
                )

                is RecipeUiState.Ready -> RecipeSheet(
                    recipeId = recipeId,
                    recipe = state,
                    actions = actions,
                    onPlateClick = { showPhotoPrompt = true },
                )
            }
        }
    }
    if (confirmDelete && ready != null) {
        ConfirmDialog(
            title = stringResource(R.string.recipe_delete_title),
            message = stringResource(R.string.recipe_delete_message, ready.title),
            confirmLabel = stringResource(R.string.recipe_delete_confirm),
            dismissLabel = stringResource(R.string.recipe_keep),
            destructive = true,
            onConfirm = {
                confirmDelete = false
                actions.onDelete()
            },
            onDismissRequest = { confirmDelete = false },
        )
    }
    if (showPhotoPrompt && ready != null) {
        PhotoSourceSheet(
            hasPhoto = ready.photo != null,
            onDismiss = { showPhotoPrompt = false },
            onUploadImage = {
                showPhotoPrompt = false
                actions.onPickPhoto()
            },
            onTakePhoto = {
                showPhotoPrompt = false
                actions.onTakePhoto()
            },
        )
    }
}

/** What a library card already knows about the recipe it opens. */
@Immutable
internal class LoadingHero(val title: String, val photo: File?)

/** The recipe page's scrolling column, centred and capped as wide screens read best. */
@Composable
private fun SheetColumn(content: @Composable ColumnScope.(expanded: Boolean) -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val expanded = maxWidth >= 840.dp
        val edge = if (maxWidth >= 600.dp) 24.dp else 16.dp
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = if (expanded) 1160.dp else 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    // In the library's detail pane the nav pill floats over the end.
                    .padding(start = edge, end = edge, top = 16.dp, bottom = 16.dp + LocalNavPillClearance.current),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                content(expanded)
            }
        }
    }
}

@Composable
private fun RecipeSheet(
    recipeId: String,
    recipe: RecipeUiState.Ready,
    actions: RecipeActions,
    onPlateClick: () -> Unit,
) {
    SheetColumn { expanded ->
        RecipeHero(
            title = recipe.title,
            description = recipe.description,
            plateName = recipe.plateName,
            photo = recipe.photo,
            servings = recipe.servings,
            prepMinutes = recipe.prepMinutes,
            cookMinutes = recipe.cookMinutes,
            servingsChoices = recipe.servingsLinks,
            onSelectServings = actions.onSelectServings,
            plateModifier = Modifier.sharedPlate(recipeId),
            onPlateClick = onPlateClick,
        )
        if (recipe.scaledFrom != null) {
            Text(
                text = stringResource(R.string.recipe_scaled_note, recipe.scaledFrom),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RecipeActionBar(
            view = recipe.view,
            hasSteps = recipe.steps.isNotEmpty(),
            sources = recipe.sources,
            expanded = expanded,
            actions = actions,
        )
        if (recipe.view == RecipeView.Chart) {
            FlowChartSection(
                chart = recipe.chart,
                onFocusStep = actions.onFocusStep,
                onPrevious = {
                    recipe.chart.detail?.let { actions.onFocusStep(it.step - 1) }
                },
                onNext = {
                    recipe.chart.detail?.let { actions.onFocusStep(it.step + 1) }
                },
                onExit = actions.onExitStep,
            )
        } else {
            if (expanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    IngredientsSection(
                        ingredients = recipe.ingredients,
                        modifier = Modifier.width(360.dp),
                    )
                    MethodSection(steps = recipe.steps, modifier = Modifier.weight(1f))
                }
            } else {
                IngredientsSection(ingredients = recipe.ingredients)
                MethodSection(steps = recipe.steps)
            }
            NotesPreview(note = recipe.latestNote, onOpenNotes = actions.onNotes)
            DishPhotoSection(
                photoAvailable = recipe.photo != null,
                thumbnails = recipe.thumbnails,
                onPickPhoto = actions.onPickPhoto,
                onRemovePhoto = actions.onRemovePhoto,
                onChooseThumbnail = actions.onChooseThumbnail,
                onDiscardThumbnails = actions.onDiscardThumbnails,
            )
            FilingSection(
                folder = recipe.folder,
                cuisine = recipe.cuisine,
                onSave = actions.onSaveFiling,
            )
        }
    }
}

@Composable
private fun RecipeActionBar(
    view: RecipeView,
    hasSteps: Boolean,
    sources: List<Source>,
    expanded: Boolean,
    actions: RecipeActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasSteps) {
                Button(
                    onClick = actions.onStartCooking,
                    modifier = if (expanded) Modifier else Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.recipe_start_cooking))
                }
            }
            OutlinedButton(onClick = actions.onAsk) {
                Text(stringResource(R.string.recipe_ask))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ViewToggle(view = view, onCard = actions.onShowCard, onChart = actions.onShowChart)
            if (sources.isNotEmpty()) {
                SourcesMenu(sources = sources, onOpen = actions.onOpenSource)
            }
        }
    }
}

/** The recipe's web sources folded behind one quiet count, matching the web page. */
@Composable
private fun SourcesMenu(sources: List<Source>, onOpen: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { expanded = true },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        ) {
            Text(pluralStringResource(R.plurals.recipe_sources_count, sources.size, sources.size))
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            sources.forEach { source ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = source.title.ifBlank { source.url },
                            modifier = Modifier.widthIn(max = 240.dp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {
                        expanded = false
                        onOpen(source.url)
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewToggle(view: RecipeView, onCard: () -> Unit, onChart: () -> Unit) {
    val interactions = remember { List(2) { MutableInteractionSource() } }
    ButtonGroup(
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
    ) {
        customItem(
            buttonGroupContent = {
                ToggleButton(
                    checked = view == RecipeView.Card,
                    onCheckedChange = { if (it) onCard() },
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    interactionSource = interactions[0],
                ) {
                    Text(stringResource(R.string.recipe_card))
                }
            },
            menuContent = { menu ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.recipe_card)) },
                    onClick = {
                        onCard()
                        menu.dismiss()
                    },
                )
            },
        )
        customItem(
            buttonGroupContent = {
                ToggleButton(
                    checked = view == RecipeView.Chart,
                    onCheckedChange = { if (it) onChart() },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    interactionSource = interactions[1],
                ) {
                    Text(stringResource(R.string.recipe_flow_chart))
                }
            },
            menuContent = { menu ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.recipe_flow_chart)) },
                    onClick = {
                        onChart()
                        menu.dismiss()
                    },
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhotoSourceSheet(
    hasPhoto: Boolean,
    onDismiss: () -> Unit,
    onUploadImage: () -> Unit,
    onTakePhoto: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(
                    if (hasPhoto) R.string.recipe_change_photo else R.string.recipe_add_photo,
                ),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = stringResource(R.string.recipe_photo_prompt_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onUploadImage, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.PhotoLibrary, contentDescription = null)
                Text(
                    text = stringResource(R.string.recipe_photo_upload_image),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            OutlinedButton(onClick = onTakePhoto, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.PhotoCamera, contentDescription = null)
                Text(
                    text = stringResource(R.string.recipe_photo_take_photo),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.recipe_photo_cancel))
            }
        }
    }
}

private fun newCameraPhotoFile(context: Context): File {
    val directory = File(context.cacheDir, "camera")
    directory.mkdirs()
    // Best-effort cleanup for captures interrupted by the app or process dying.
    val staleBefore = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    directory.listFiles()?.forEach { file ->
        if (file.isFile && file.lastModified() < staleBefore) file.delete()
    }
    return File.createTempFile("photo-", ".jpg", directory)
}

@Preview(name = "Recipe light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Recipe dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun RecipePreview() {
    RecipeTheme(dynamicColor = false) {
        RecipeContent(
            recipeId = "preview",
            state = previewRecipe(),
            actions = RecipeActions(),
        )
    }
}

@Preview(name = "Recipe chart", showBackground = true, widthDp = 900, heightDp = 800)
@Composable
private fun RecipeChartPreview() {
    RecipeTheme(dynamicColor = false) {
        RecipeContent(
            recipeId = "preview",
            state = previewRecipe(requestedStep = 2, view = RecipeView.Chart),
            actions = RecipeActions(),
        )
    }
}

private fun previewRecipe(
    requestedStep: Int? = null,
    view: RecipeView = RecipeView.Card,
): RecipeUiState.Ready {
    val ingredients = listOf(
        IngredientUi("eggs", "6", "", false),
        IngredientUi("tomatoes", "800", "g", false),
        IngredientUi("olive oil", "2", "tbsp", true),
    )
    val steps = listOf(
        StepUi(1, "Sizzle the olive oil in a wide pan.", listOf("2 tbsp olive oil"), 120),
        StepUi(2, "Simmer the tomatoes until thick.", listOf("800 g tomatoes"), 600),
        StepUi(3, "Crack in the eggs, cover, and poach.", listOf("6 eggs"), 300),
    )
    val scale = Scale.of(4, null)
    return RecipeUiState.Ready(
        title = "Shakshuka",
        description = "Eggs poached in a spiced tomato sauce.",
        plateName = "Shakshuka",
        photo = null,
        servings = 4,
        prepMinutes = 10,
        cookMinutes = 25,
        servingsLinks = scale.links(),
        scaledFrom = null,
        ingredients = ingredients,
        steps = steps,
        sources = listOf(Source("Serious Eats", "https://www.seriouseats.com/shakshuka")),
        chart = buildChart(
            title = "Shakshuka",
            chartJson = "",
            ingredients = listOf(
                BlockLine("a", "eggs", "6", "", false),
                BlockLine("b", "tomatoes", "800", "g", false),
                BlockLine("c", "olive oil", "2", "tbsp", true),
            ),
            steps = steps.map { ChartStepInput(it.text, it.ingredients) },
            requested = requestedStep,
            scale = scale,
        ),
        view = view,
        folder = "breakfast",
        cuisine = "middle-eastern",
        thumbnails = emptyList(),
        latestNote = NoteUi("The eggs needed two extra minutes.", "15 Oct 2026, 22:11", false),
    )
}

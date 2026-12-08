package com.reciperepository.app.ui.transfer

import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.settings.CardNote
import com.reciperepository.app.ui.settings.ErrorNote
import com.reciperepository.app.ui.settings.SettingsCard
import com.reciperepository.app.ui.settings.SubmitButton
import com.reciperepository.app.ui.theme.RecipeTheme
import java.time.LocalDate

/** The Library data screen's buttons; the route wires them to the system file pickers. */
internal class TransferActions(
    val onBack: () -> Unit = {},
    val onExport: () -> Unit = {},
    val onImport: () -> Unit = {},
)

/** Export the whole library to a JSON file, or import recipes from one. */
@Composable
fun TransferScreen(onBack: () -> Unit) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val viewModel = appViewModel<TransferViewModel> { container, _ ->
        TransferViewModel(container.recipes, resolver)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(JSON_MIME),
    ) { uri -> if (uri != null) viewModel.exportAll(uri) }
    // Some file managers label a .json file text/plain, so both types are offered.
    val importer = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) viewModel.importFrom(uri) }
    TransferContent(
        state = state,
        actions = TransferActions(
            onBack = onBack,
            onExport = { exporter.launch("recipes-${LocalDate.now()}.json") },
            onImport = { importer.launch(arrayOf(JSON_MIME, "text/plain")) },
        ),
    )
}

internal const val JSON_MIME = "application/json"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransferContent(state: TransferUiState, actions: TransferActions) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = stringResource(R.string.transfer_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.transfer_back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .speckleBackground(),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SettingsCard(title = stringResource(R.string.transfer_export_title)) {
                    CardNote(stringResource(R.string.transfer_export_note))
                    SubmitButton(
                        label = stringResource(R.string.transfer_export_all),
                        busy = state.busy,
                        onClick = actions.onExport,
                        modifier = Modifier.testTag("transfer-export"),
                    )
                }
                SettingsCard(title = stringResource(R.string.transfer_import_title)) {
                    CardNote(stringResource(R.string.transfer_import_note))
                    SubmitButton(
                        label = stringResource(R.string.transfer_import_file),
                        busy = state.busy,
                        onClick = actions.onImport,
                        modifier = Modifier.testTag("transfer-import"),
                    )
                }
                state.result?.let { ResultCard(it) }
            }
        }
    }
}

@Composable
private fun ResultCard(result: TransferResult) {
    when (result) {
        is TransferResult.Exported -> Text(
            text = pluralStringResource(R.plurals.transfer_exported, result.count, result.count),
            modifier = Modifier.testTag("transfer-result"),
            style = MaterialTheme.typography.titleMedium,
        )
        is TransferResult.Imported -> Column(
            modifier = Modifier.testTag("transfer-result"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val count = result.titles.size
            Text(
                text = pluralStringResource(R.plurals.transfer_imported, count, count),
                style = MaterialTheme.typography.titleMedium,
            )
            result.titles.forEach { Text(text = it, style = MaterialTheme.typography.bodyMedium) }
        }
        is TransferResult.Rejected -> Column(
            modifier = Modifier.testTag("transfer-result"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            result.errors.forEach { ErrorNote(it) }
            Text(
                text = stringResource(R.string.transfer_rejected),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        is TransferResult.Failed -> ErrorNote(result.message, Modifier.testTag("transfer-result"))
    }
}

@Preview(name = "Library data light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Library data dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun TransferPreview() {
    RecipeTheme(dynamicColor = false) {
        TransferContent(
            state = TransferUiState(
                result = TransferResult.Rejected(
                    listOf("Recipe 2: the title is required.", "Recipe 3: step 1 has no text."),
                ),
            ),
            actions = TransferActions(),
        )
    }
}

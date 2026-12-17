package com.reciperepository.app.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.EndpointSetup
import com.reciperepository.app.data.repo.DisplaySettings
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.data.repo.ThemeMode

@Composable
internal fun CleanerCard(
    state: CleanerCardState,
    endpoints: List<EndpointSetup>,
    actions: SettingsActions,
) {
    SettingsCard(
        title = stringResource(R.string.settings_cleaner_title),
        status = {
            StatusChip(
                text = if (state.configured) {
                    stringResource(R.string.settings_cleaner_ready)
                } else {
                    stringResource(R.string.settings_cleaner_not_connected)
                },
                connected = state.configured,
            )
        },
    ) {
        CardNote(stringResource(R.string.settings_cleaner_note))
        val sameAsAi = stringResource(R.string.settings_cleaner_same_as_ai)
        val providerOptions = listOf(
            "" to sameAsAi,
            PROVIDER_CODEX to stringResource(R.string.settings_ai_codex),
            PROVIDER_CLAUDE to stringResource(R.string.settings_ai_claude),
        ) + endpoints.map { it.id to it.name }
        ChoiceField(
            label = stringResource(R.string.settings_cleaner_provider),
            value = providerOptions.firstOrNull { it.first == state.provider }?.second ?: sameAsAi,
            options = providerOptions,
            onSelect = actions.selectCleanerProvider,
            buttonModifier = Modifier.testTag("settings-cleaner-provider"),
        )
        ModelField(
            value = state.model,
            onValueChange = actions.updateCleanerModel,
            options = state.modelOptions,
            placeholder = stringResource(R.string.settings_cleaner_provider_model),
            blankOption = stringResource(R.string.settings_cleaner_provider_model),
            onPick = { model ->
                actions.updateCleanerModel(model)
                actions.saveCleanerModel(model)
            },
            onSave = { actions.saveCleanerModel(state.model) },
            menuModifier = Modifier.testTag("settings-cleaner-model-menu"),
            saveModifier = Modifier.testTag("settings-cleaner-model-save"),
        )
    }
}

@Composable
internal fun WebSearchCard(
    state: WebSearchCardState,
    busy: Busy?,
    key: TextFieldState,
    actions: SettingsActions,
) {
    SettingsCard(
        title = stringResource(R.string.settings_web_search_title),
        status = {
            if (state.savedProvider.isEmpty()) {
                StatusChip(stringResource(R.string.settings_web_search_builtin), connected = false)
            } else {
                StatusChip(ProviderPresets.webSearchLabel(state.savedProvider), connected = true)
            }
        },
    ) {
        CardNote(stringResource(R.string.settings_web_search_note))
        if (state.savedProvider.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = ProviderPresets.webSearchLabel(state.savedProvider),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(R.string.settings_web_search_key, state.savedKeyMasked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SubmitTextButton(
                    label = stringResource(R.string.settings_web_search_remove),
                    busy = busy == Busy.SearchKey,
                    onClick = actions.removeWebSearchKey,
                    modifier = Modifier.testTag("settings-web-search-remove"),
                )
            }
        }
        Text(
            text = stringResource(
                if (state.savedProvider.isEmpty()) {
                    R.string.settings_web_search_add
                } else {
                    R.string.settings_web_search_replace
                },
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        ChoiceField(
            label = stringResource(R.string.settings_web_search_provider),
            value = ProviderPresets.webSearch.firstOrNull { it.key == state.provider }?.label
                ?: state.provider,
            options = ProviderPresets.webSearch.map { it.key to it.label },
            onSelect = actions.selectWebSearchProvider,
            buttonModifier = Modifier.testTag("settings-web-search-provider"),
        )
        SecretField(
            state = key,
            label = stringResource(R.string.settings_web_search_api_key),
            modifier = Modifier.testTag("settings-web-search-key"),
            onDone = actions.saveWebSearchKey,
        )
        SubmitButton(
            label = stringResource(R.string.settings_web_search_save),
            busy = busy == Busy.SearchKey,
            onClick = actions.saveWebSearchKey,
        )
    }
}

@Composable
internal fun UnitsCard(selected: MeasurementSystem, actions: SettingsActions) {
    SettingsCard(
        title = stringResource(R.string.settings_units_title),
        status = { StatusChip(measurementLabel(selected), connected = true) },
    ) {
        CardNote(stringResource(R.string.settings_units_note))
        RadioGroup {
            MeasurementSystem.entries.forEach { system ->
                RadioRow(
                    label = measurementOptionLabel(system),
                    selected = selected == system,
                    onSelect = { actions.selectMeasurement(system) },
                    modifier = Modifier.testTag("settings-units-${system.db}"),
                )
            }
        }
    }
}

@Composable
private fun measurementLabel(system: MeasurementSystem): String = when (system) {
    MeasurementSystem.Metric -> stringResource(R.string.settings_units_metric)
    MeasurementSystem.Imperial -> stringResource(R.string.settings_units_imperial)
    MeasurementSystem.Source -> stringResource(R.string.settings_units_source)
}

@Composable
private fun measurementOptionLabel(system: MeasurementSystem): String = when (system) {
    MeasurementSystem.Metric -> stringResource(R.string.settings_units_metric_option)
    MeasurementSystem.Imperial -> stringResource(R.string.settings_units_imperial_option)
    MeasurementSystem.Source -> stringResource(R.string.settings_units_source_option)
}

@Composable
internal fun ChatCard(enabled: Boolean, actions: SettingsActions) {
    SettingsCard(
        title = stringResource(R.string.settings_chat_title),
        status = {
            StatusChip(
                text = stringResource(
                    if (enabled) R.string.settings_chat_on else R.string.settings_chat_off,
                ),
                connected = enabled,
            )
        },
    ) {
        CardNote(stringResource(R.string.settings_chat_note))
        SwitchRow(
            label = stringResource(R.string.settings_chat_show),
            checked = enabled,
            onCheckedChange = actions.setChatEnabled,
        )
    }
}

@Composable
internal fun SyncCard(hub: String?, actions: SettingsActions) {
    val chip = when (hub) {
        "cloud" -> stringResource(R.string.sync_card_cloud)
        "server" -> stringResource(R.string.sync_card_server)
        else -> stringResource(R.string.sync_card_off)
    }
    SettingsCard(
        title = stringResource(R.string.sync_card_title),
        status = { StatusChip(chip, connected = hub != null) },
    ) {
        CardNote(stringResource(R.string.sync_card_note))
        OutlinedButton(
            onClick = actions.openSync,
            modifier = Modifier.testTag("settings-sync"),
        ) {
            Text(stringResource(R.string.sync_card_open))
        }
    }
}

@Composable
internal fun DisplayCard(display: DisplaySettings, actions: SettingsActions) {
    val supportsDynamicColour = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val themeLabel = when (display.themeMode) {
        ThemeMode.System -> stringResource(R.string.settings_display_chip_system)
        ThemeMode.Light -> stringResource(R.string.settings_display_chip_light)
        ThemeMode.Dark -> stringResource(R.string.settings_display_chip_dark)
    }
    SettingsCard(
        title = stringResource(R.string.settings_display_title),
        status = { StatusChip(themeLabel, connected = true) },
    ) {
        CardNote(stringResource(R.string.settings_display_note))
        RadioGroup {
            RadioRow(
                label = stringResource(R.string.settings_display_system),
                selected = display.themeMode == ThemeMode.System,
                onSelect = { actions.selectTheme(ThemeMode.System) },
            )
            RadioRow(
                label = stringResource(R.string.settings_display_light),
                selected = display.themeMode == ThemeMode.Light,
                onSelect = { actions.selectTheme(ThemeMode.Light) },
            )
            RadioRow(
                label = stringResource(R.string.settings_display_dark),
                selected = display.themeMode == ThemeMode.Dark,
                onSelect = { actions.selectTheme(ThemeMode.Dark) },
            )
        }
        SwitchRow(
            label = stringResource(R.string.settings_display_dynamic),
            checked = display.dynamicColour,
            onCheckedChange = actions.setDynamicColour,
            enabled = supportsDynamicColour,
        )
        if (!supportsDynamicColour) {
            CardNote(stringResource(R.string.settings_display_dynamic_needs_api))
        }
    }
}

@Composable
internal fun LibraryDataCard(actions: SettingsActions) {
    SettingsCard(title = stringResource(R.string.settings_data_title)) {
        CardNote(stringResource(R.string.settings_data_note))
        OutlinedButton(
            onClick = actions.onOpenLibraryData,
            modifier = Modifier.testTag("settings-library-data"),
        ) {
            Text(stringResource(R.string.settings_data_open))
        }
    }
}

@Composable
internal fun AboutCard() {
    SettingsCard(
        title = stringResource(R.string.settings_about_title),
        status = { StatusChip(stringResource(R.string.settings_about_status), connected = true) },
    ) {
        CardNote(stringResource(R.string.settings_about_text))
    }
}

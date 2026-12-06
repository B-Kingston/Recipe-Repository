package com.reciperepository.app.ui.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.EndpointSetup
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.data.repo.ThemeMode
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.ui.components.SectionHeader

/** A settings tray: flat surface, one rim, a title, and a status chip. */
@Composable
internal fun SettingsCard(
    title: String,
    modifier: Modifier = Modifier,
    status: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    OutlinedCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = title,
                action = status?.let { chip -> { chip() } },
            )
            content()
        }
    }
}

/** Connected reads as a check on steel; missing or refused explains itself in enamel red. */
@Composable
internal fun StatusChip(text: String, connected: Boolean, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = if (connected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        contentColor = if (connected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onErrorContainer
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (connected) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A save's notice or failure, in the card that produced it. */
@Composable
internal fun CardMessage(message: SettingsMessage?, card: SettingsCard) {
    val shown = message?.takeIf { it.card == card } ?: return
    val text = when (shown) {
        is SettingsMessage.Notice -> stringResource(shown.textRes)
        is SettingsMessage.Failed -> shown.text
    }
    NoticeSurface(text = text, isError = shown.isError)
}

@Composable
private fun NoticeSurface(text: String, isError: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CardNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A titled dropdown of fixed choices. */
@Composable
private fun ChoiceField(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    buttonModifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = buttonModifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "$label: $value" },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text = value,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                )
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (optionValue, optionLabel) ->
                    DropdownMenuItem(
                        text = { Text(optionLabel) },
                        onClick = {
                            expanded = false
                            onSelect(optionValue)
                        },
                    )
                }
            }
        }
    }
}

/** A model field with the discovered models behind its arrow; an endpoint may also type one. */
@Composable
private fun ModelField(
    value: String,
    onValueChange: (String) -> Unit,
    options: List<String>,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    readOnly: Boolean = false,
    onOpenOptions: (() -> Unit)? = null,
    menuModifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.settings_ai_model)) },
            placeholder = placeholder?.let { { Text(it) } },
            readOnly = readOnly,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            trailingIcon = {
                IconButton(
                    onClick = {
                        onOpenOptions?.invoke()
                        expanded = true
                    },
                    modifier = menuModifier,
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = stringResource(R.string.settings_ai_choose_model),
                    )
                }
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        expanded = false
                        onValueChange(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun RadioRow(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** A pasted key, masked: the server renders these fields as password inputs. */
@Suppress("DEPRECATION") // OutlinedTextField's only mask; BasicSecureTextField would drop its label and rim.
@Composable
private fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun AiProviderCard(
    state: AiCardState,
    message: SettingsMessage?,
    actions: SettingsActions,
) {
    SettingsCard(
        title = stringResource(R.string.settings_ai_title),
        status = { AiStatusChip(state) },
    ) {
        CardMessage(message, SettingsCard.Ai)
        if (state.activeRefused && !(message?.card == SettingsCard.Ai && message.isError)) {
            NoticeSurface(text = stringResource(R.string.settings_ai_refused), isError = true)
        }
        Text(
            text = stringResource(R.string.settings_ai_generate_with),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SubscriptionRow(
            title = stringResource(R.string.settings_ai_codex),
            selected = state.provider == PROVIDER_CODEX,
            connected = state.codex.configured,
            refused = state.codex.refused,
            onSelect = { actions.selectProvider(PROVIDER_CODEX) },
            actions = actions,
            provider = PROVIDER_CODEX,
        )
        SubscriptionRow(
            title = stringResource(R.string.settings_ai_claude),
            selected = state.provider == PROVIDER_CLAUDE,
            connected = state.claude.configured,
            refused = state.claude.refused,
            onSelect = { actions.selectProvider(PROVIDER_CLAUDE) },
            actions = actions,
            provider = PROVIDER_CLAUDE,
        )
        state.endpoints.forEach { endpoint ->
            EndpointRow(
                endpoint = endpoint,
                selected = state.provider == endpoint.id,
                onSelect = { actions.selectProvider(endpoint.id) },
                actions = actions,
            )
        }
        AiProviderDetails(state, actions)
        NewEndpointForm(state.newEndpoint, actions)
    }
}

@Composable
private fun AiStatusChip(state: AiCardState) {
    val health = state.healthFor(state.provider)
    val text = when {
        health.refused && (state.provider == PROVIDER_CODEX || state.provider == PROVIDER_CLAUDE) ->
            stringResource(R.string.settings_ai_status_sign_in_expired)
        health.refused -> stringResource(R.string.settings_ai_status_key_rejected)
        health.configured -> stringResource(R.string.settings_ai_status_connected)
        else -> stringResource(R.string.settings_ai_status_not_connected)
    }
    StatusChip(text = text, connected = health.configured && !health.refused)
}

@Composable
private fun SubscriptionRow(
    title: String,
    selected: Boolean,
    connected: Boolean,
    refused: Boolean,
    onSelect: () -> Unit,
    actions: SettingsActions,
    provider: String,
) {
    ProviderRow(
        title = title,
        selected = selected,
        onSelect = onSelect,
        modifier = Modifier.testTag("settings-provider-$provider"),
        status = {
            if (!connected) {
                Text(
                    text = stringResource(R.string.settings_ai_status_not_connected),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (refused) {
                Text(
                    text = stringResource(R.string.settings_ai_status_sign_in_expired),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        actions = if (connected) {
            {
                TextButton(onClick = { actions.checkLogin(provider) }) {
                    Text(stringResource(R.string.settings_ai_refresh_sign_in))
                }
                TextButton(
                    onClick = if (provider == PROVIDER_CODEX) actions.startCodex else actions.startClaude,
                ) {
                    Text(stringResource(R.string.settings_ai_reconnect))
                }
                TextButton(onClick = { actions.askDisconnect(provider) }) {
                    Text(stringResource(R.string.settings_ai_disconnect))
                }
            }
        } else {
            {}
        },
    )
}

@Composable
private fun EndpointRow(
    endpoint: EndpointSetup,
    selected: Boolean,
    onSelect: () -> Unit,
    actions: SettingsActions,
) {
    ProviderRow(
        title = endpoint.name,
        selected = selected,
        onSelect = onSelect,
        modifier = Modifier.testTag("settings-provider-${endpoint.id}"),
        status = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.settings_ai_key, endpoint.keyMasked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (endpoint.keyRejected) {
                    Text(
                        text = stringResource(R.string.settings_ai_status_key_rejected),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        actions = {
            TextButton(onClick = { actions.checkLogin(endpoint.id) }) {
                Text(stringResource(R.string.settings_ai_test_key))
            }
            val removeDescription = stringResource(R.string.settings_ai_remove_description, endpoint.name)
            TextButton(
                onClick = { actions.askRemoveEndpoint(endpoint.id) },
                modifier = Modifier.semantics { contentDescription = removeDescription },
            ) {
                Text(stringResource(R.string.settings_ai_remove))
            }
        },
    )
}

@Composable
private fun ProviderRow(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    status: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge)
                status()
            }
        }
        FlowRow(
            modifier = Modifier.padding(start = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            actions()
        }
    }
}

@Composable
private fun AiProviderDetails(state: AiCardState, actions: SettingsActions) {
    when (state.provider) {
        PROVIDER_CODEX -> SubscriptionDetails(
            connected = state.codex.configured,
            hint = stringResource(R.string.settings_ai_codex_model_hint),
            connectLabel = stringResource(R.string.settings_ai_connect_codex),
            onConnect = actions.startCodex,
            model = state.model,
            options = state.modelOptions,
            onModel = actions.selectModel,
        )
        PROVIDER_CLAUDE -> SubscriptionDetails(
            connected = state.claude.configured,
            hint = stringResource(R.string.settings_ai_claude_model_hint),
            connectLabel = stringResource(R.string.settings_ai_connect_claude),
            onConnect = actions.startClaude,
            model = state.model,
            options = state.modelOptions,
            onModel = actions.selectModel,
        )
        else -> {
            val endpoint = state.endpoints.firstOrNull { it.id == state.provider }
            if (endpoint != null) {
                ModelField(
                    value = state.model,
                    onValueChange = actions.selectModel,
                    options = state.modelOptions,
                    modifier = Modifier.testTag("settings-ai-model"),
                    placeholder = endpoint.defaultModel.ifEmpty {
                        stringResource(R.string.settings_ai_model_name)
                    },
                    menuModifier = Modifier.testTag("settings-ai-model-menu"),
                )
                if (!endpoint.hasWebSearch) {
                    CardNote(stringResource(R.string.settings_ai_no_web_search))
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.settings_ai_reasoning_effort),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ReasoningEffort.entries.forEach { effort ->
                FilterChip(
                    selected = state.effort == effort,
                    onClick = { actions.selectEffort(effort) },
                    label = { Text(effort.wire) },
                )
            }
        }
    }
    Button(onClick = actions.saveAi) {
        Text(stringResource(R.string.settings_ai_save))
    }
}

@Composable
private fun SubscriptionDetails(
    connected: Boolean,
    hint: String,
    connectLabel: String,
    onConnect: () -> Unit,
    model: String,
    options: List<String>,
    onModel: (String) -> Unit,
) {
    if (connected) {
        ModelField(
            value = model,
            onValueChange = onModel,
            options = options,
            modifier = Modifier.testTag("settings-ai-model"),
            readOnly = true,
            menuModifier = Modifier.testTag("settings-ai-model-menu"),
        )
    } else {
        CardNote(hint)
        Button(onClick = onConnect) {
            Text(connectLabel)
        }
    }
}

@Composable
private fun NewEndpointForm(form: NewEndpoint, actions: SettingsActions) {
    HorizontalDivider()
    Text(
        text = stringResource(R.string.settings_ai_add_title),
        style = MaterialTheme.typography.titleMedium,
    )
    val preset = ProviderPresets.byKey(form.presetKey) ?: ProviderPresets.all.first()
    ChoiceField(
        label = stringResource(R.string.settings_ai_provider),
        value = preset.label,
        options = ProviderPresets.all.map { it.key to it.label },
        onSelect = actions.updateNewEndpointPreset,
        buttonModifier = Modifier.testTag("settings-preset"),
    )
    if (preset.custom) {
        OutlinedTextField(
            value = form.baseUrl,
            onValueChange = actions.updateNewEndpointBaseUrl,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings-base-url"),
            label = { Text(stringResource(R.string.settings_ai_server_url)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            value = form.model,
            onValueChange = actions.updateNewEndpointModel,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings-endpoint-model"),
            label = { Text(stringResource(R.string.settings_ai_model_other)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        )
    }
    SecretField(
        value = form.apiKey,
        onValueChange = actions.updateNewEndpointKey,
        label = stringResource(R.string.settings_ai_api_key),
        modifier = Modifier.testTag("settings-api-key"),
    )
    Button(onClick = actions.addEndpoint) {
        Text(stringResource(R.string.settings_ai_add))
    }
}

@Composable
internal fun CleanerCard(
    state: CleanerCardState,
    endpoints: List<EndpointSetup>,
    message: SettingsMessage?,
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
        CardMessage(message, SettingsCard.Cleaner)
        CardNote(stringResource(R.string.settings_cleaner_note))
        val providerOptions = listOf(
            "" to stringResource(R.string.settings_cleaner_same_as_ai),
            PROVIDER_CODEX to stringResource(R.string.settings_ai_codex),
            PROVIDER_CLAUDE to stringResource(R.string.settings_ai_claude),
        ) + endpoints.map { it.id to it.name }
        ChoiceField(
            label = stringResource(R.string.settings_cleaner_provider),
            value = providerOptions.firstOrNull { it.first == state.provider }?.second
                ?: stringResource(R.string.settings_cleaner_same_as_ai),
            options = providerOptions,
            onSelect = actions.selectCleanerProvider,
            buttonModifier = Modifier.testTag("settings-cleaner-provider"),
        )
        ModelField(
            value = state.model,
            onValueChange = actions.updateCleanerModel,
            options = state.modelOptions,
            placeholder = stringResource(R.string.settings_cleaner_provider_model),
            onOpenOptions = actions.loadCleanerModels,
            menuModifier = Modifier.testTag("settings-cleaner-model-menu"),
        )
        Button(onClick = actions.saveCleaner) {
            Text(stringResource(R.string.settings_cleaner_save))
        }
    }
}

@Composable
internal fun WebSearchCard(
    state: WebSearchCardState,
    message: SettingsMessage?,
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
        CardMessage(message, SettingsCard.WebSearch)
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
                TextButton(
                    onClick = actions.removeWebSearchKey,
                    modifier = Modifier.testTag("settings-web-search-remove"),
                ) {
                    Text(stringResource(R.string.settings_web_search_remove))
                }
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
            value = state.key,
            onValueChange = actions.updateWebSearchKey,
            label = stringResource(R.string.settings_web_search_api_key),
            modifier = Modifier.testTag("settings-web-search-key"),
        )
        Button(onClick = actions.saveWebSearchKey) {
            Text(stringResource(R.string.settings_web_search_save))
        }
    }
}

@Composable
internal fun UnitsCard(
    state: UnitsCardState,
    message: SettingsMessage?,
    actions: SettingsActions,
) {
    SettingsCard(
        title = stringResource(R.string.settings_units_title),
        status = { StatusChip(measurementLabel(state.saved), connected = true) },
    ) {
        CardMessage(message, SettingsCard.Units)
        CardNote(stringResource(R.string.settings_units_note))
        MeasurementSystem.entries.forEach { system ->
            RadioRow(
                label = measurementOptionLabel(system),
                selected = state.selected == system,
                onSelect = { actions.selectMeasurement(system) },
                modifier = Modifier.testTag("settings-units-${system.db}"),
            )
        }
        Button(onClick = actions.saveUnits) {
            Text(stringResource(R.string.settings_units_save))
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
internal fun ChatCard(
    state: ChatCardState,
    message: SettingsMessage?,
    actions: SettingsActions,
) {
    SettingsCard(
        title = stringResource(R.string.settings_chat_title),
        status = {
            StatusChip(
                text = stringResource(
                    if (state.saved) R.string.settings_chat_on else R.string.settings_chat_off,
                ),
                connected = state.saved,
            )
        },
    ) {
        CardMessage(message, SettingsCard.Chat)
        CardNote(stringResource(R.string.settings_chat_note))
        SwitchRow(
            label = stringResource(R.string.settings_chat_show),
            checked = state.enabled,
            onCheckedChange = actions.setChatEnabled,
        )
        Button(onClick = actions.saveChat) {
            Text(stringResource(R.string.settings_chat_save))
        }
    }
}

@Composable
internal fun DisplayCard(
    state: DisplayCardState,
    message: SettingsMessage?,
    actions: SettingsActions,
) {
    val supportsDynamicColour = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val themeLabel = when (state.savedTheme) {
        ThemeMode.System -> stringResource(R.string.settings_display_chip_system)
        ThemeMode.Light -> stringResource(R.string.settings_display_chip_light)
        ThemeMode.Dark -> stringResource(R.string.settings_display_chip_dark)
    }
    SettingsCard(
        title = stringResource(R.string.settings_display_title),
        status = { StatusChip(themeLabel, connected = true) },
    ) {
        CardMessage(message, SettingsCard.Display)
        CardNote(stringResource(R.string.settings_display_note))
        RadioRow(
            label = stringResource(R.string.settings_display_system),
            selected = state.theme == ThemeMode.System,
            onSelect = { actions.selectTheme(ThemeMode.System) },
        )
        RadioRow(
            label = stringResource(R.string.settings_display_light),
            selected = state.theme == ThemeMode.Light,
            onSelect = { actions.selectTheme(ThemeMode.Light) },
        )
        RadioRow(
            label = stringResource(R.string.settings_display_dark),
            selected = state.theme == ThemeMode.Dark,
            onSelect = { actions.selectTheme(ThemeMode.Dark) },
        )
        SwitchRow(
            label = stringResource(R.string.settings_display_dynamic),
            checked = state.dynamicColour,
            onCheckedChange = actions.setDynamicColour,
            enabled = supportsDynamicColour,
        )
        if (!supportsDynamicColour) {
            CardNote(stringResource(R.string.settings_display_dynamic_needs_api))
        }
        Button(onClick = actions.saveDisplay) {
            Text(stringResource(R.string.settings_display_save))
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

package com.reciperepository.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.EndpointSetup
import com.reciperepository.app.domain.ReasoningEffort

@Composable
internal fun AiProviderCard(state: AiCardState, busy: Busy?, endpointKey: TextFieldState, actions: SettingsActions) {
    val health = state.healthFor(state.provider)
    SettingsCard(
        title = stringResource(R.string.settings_ai_title),
        status = { AiStatusChip(state) },
    ) {
        if (health.refused) {
            ErrorNote(stringResource(R.string.settings_ai_refused))
        }
        Text(
            text = stringResource(R.string.settings_ai_generate_with),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RadioGroup {
            SubscriptionRow(
                title = stringResource(R.string.settings_ai_codex),
                selected = state.provider == PROVIDER_CODEX,
                connected = state.codex.configured,
                refused = state.codex.refused,
                onSelect = { actions.selectProvider(PROVIDER_CODEX) },
                actions = actions,
                provider = PROVIDER_CODEX,
                busy = busy,
            )
            SubscriptionRow(
                title = stringResource(R.string.settings_ai_claude),
                selected = state.provider == PROVIDER_CLAUDE,
                connected = state.claude.configured,
                refused = state.claude.refused,
                // Claude cannot be saved until it is connected, so tapping it signs in.
                onSelect = {
                    if (state.claude.configured) {
                        actions.selectProvider(PROVIDER_CLAUDE)
                    } else {
                        actions.startClaude()
                    }
                },
                actions = actions,
                provider = PROVIDER_CLAUDE,
                busy = busy,
            )
            state.endpoints.forEach { endpoint ->
                EndpointRow(
                    endpoint = endpoint,
                    selected = state.provider == endpoint.id,
                    onSelect = { actions.selectProvider(endpoint.id) },
                    actions = actions,
                    busy = busy,
                )
            }
        }
        AiProviderDetails(state, actions)
        NewEndpointForm(state.newEndpoint, endpointKey, busy, actions)
    }
}

/** Reopens the guided AI setup without changing any saved provider choice. */
@Composable
internal fun AiSetupGuideCard(actions: SettingsActions) {
    SettingsCard(title = stringResource(R.string.settings_ai_guide_title)) {
        CardNote(stringResource(R.string.settings_ai_guide_note))
        OutlinedButton(
            onClick = actions.openAiGuide,
            modifier = Modifier.testTag("settings-ai-guide"),
        ) {
            Text(stringResource(R.string.settings_ai_guide_open))
        }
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
    busy: Busy?,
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
                SubmitTextButton(
                    label = stringResource(R.string.settings_ai_refresh_sign_in),
                    busy = busy == Busy.LoginCheck,
                    onClick = { actions.checkLogin(provider) },
                )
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
    busy: Busy?,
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
            SubmitTextButton(
                label = stringResource(R.string.settings_ai_test_key),
                busy = busy == Busy.LoginCheck,
                onClick = { actions.checkLogin(endpoint.id) },
            )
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
            onPick = actions.pickModel,
        )
        PROVIDER_CLAUDE -> SubscriptionDetails(
            connected = state.claude.configured,
            hint = stringResource(R.string.settings_ai_claude_model_hint),
            connectLabel = stringResource(R.string.settings_ai_connect_claude),
            onConnect = actions.startClaude,
            model = state.model,
            options = state.modelOptions,
            onPick = actions.pickModel,
        )
        else -> {
            val endpoint = state.endpoints.firstOrNull { it.id == state.provider }
            if (endpoint != null) {
                ModelField(
                    value = state.model,
                    onValueChange = actions.updateModel,
                    options = state.modelOptions,
                    modifier = Modifier.testTag("settings-ai-model"),
                    placeholder = endpoint.defaultModel.ifEmpty {
                        stringResource(R.string.settings_ai_model_name)
                    },
                    onPick = actions.pickModel,
                    onSave = actions.saveModel,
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
}

@Composable
private fun SubscriptionDetails(
    connected: Boolean,
    hint: String,
    connectLabel: String,
    onConnect: () -> Unit,
    model: String,
    options: List<String>,
    onPick: (String) -> Unit,
) {
    if (connected) {
        ModelField(
            value = model,
            onValueChange = {},
            options = options,
            modifier = Modifier.testTag("settings-ai-model"),
            readOnly = true,
            onPick = onPick,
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
private fun NewEndpointForm(
    form: NewEndpoint,
    endpointKey: TextFieldState,
    busy: Busy?,
    actions: SettingsActions,
) {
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
        onSelect = { key -> actions.updateNewEndpoint { it.copy(presetKey = key) } },
        buttonModifier = Modifier.testTag("settings-preset"),
    )
    if (preset.custom) {
        OutlinedTextField(
            value = form.baseUrl,
            onValueChange = { value -> actions.updateNewEndpoint { it.copy(baseUrl = value) } },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings-base-url"),
            label = { Text(stringResource(R.string.settings_ai_server_url)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            value = form.model,
            onValueChange = { value -> actions.updateNewEndpoint { it.copy(model = value) } },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings-endpoint-model"),
            label = { Text(stringResource(R.string.settings_ai_model_other)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        )
    }
    SecretField(
        state = endpointKey,
        label = stringResource(R.string.settings_ai_api_key),
        modifier = Modifier.testTag("settings-api-key"),
    )
    SubmitButton(
        label = stringResource(R.string.settings_ai_add),
        busy = busy == Busy.AddEndpoint,
        onClick = actions.addEndpoint,
    )
}

package com.reciperepository.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ui.components.ConfirmDialog
import com.reciperepository.app.ui.components.LoadingState

@Composable
internal fun SettingsConfirmDialog(confirm: SettingsConfirm, actions: SettingsActions) {
    val cancel = stringResource(R.string.settings_cancel)
    when (confirm) {
        is SettingsConfirm.RemoveEndpoint -> ConfirmDialog(
            title = stringResource(R.string.settings_remove_endpoint_title),
            message = stringResource(R.string.settings_remove_endpoint_message, confirm.name),
            confirmLabel = stringResource(R.string.settings_remove_endpoint_confirm),
            onConfirm = actions.confirm,
            onDismissRequest = actions.dismissConfirm,
            dismissLabel = cancel,
            destructive = true,
        )
        is SettingsConfirm.Disconnect -> {
            val codex = confirm.provider == PROVIDER_CODEX
            ConfirmDialog(
                title = stringResource(
                    if (codex) R.string.settings_disconnect_codex_title else R.string.settings_disconnect_claude_title,
                ),
                message = stringResource(
                    if (codex) R.string.settings_disconnect_codex_message else R.string.settings_disconnect_claude_message,
                ),
                confirmLabel = stringResource(R.string.settings_disconnect_confirm),
                onConfirm = actions.confirm,
                onDismissRequest = actions.dismissConfirm,
                dismissLabel = cancel,
                destructive = true,
            )
        }
    }
}

@Composable
internal fun SignInDialog(
    state: SignInState,
    busy: Busy?,
    claudeCode: TextFieldState,
    actions: SettingsActions,
) {
    when (state) {
        is SignInState.Starting -> AlertDialog(
            onDismissRequest = actions.dismissSignIn,
            title = { Text(stringResource(R.string.settings_codex_title)) },
            text = { LoadingState(label = stringResource(R.string.settings_signing_in)) },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = actions.dismissSignIn) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
        is SignInState.Codex -> CodexDialog(state, actions)
        is SignInState.Claude -> ClaudeDialog(state, busy, claudeCode, actions)
    }
}

@Composable
private fun CodexDialog(state: SignInState.Codex, actions: SettingsActions) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = actions.dismissSignIn,
        title = { Text(stringResource(R.string.settings_codex_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_codex_deck),
                    style = MaterialTheme.typography.bodyMedium,
                )
                StepHeading(stringResource(R.string.settings_codex_step_open))
                TextButton(onClick = { actions.onOpenUrl(state.verificationUrl) }) {
                    Text(stringResource(R.string.settings_codex_open))
                }
                StepHeading(stringResource(R.string.settings_codex_step_code))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.userCode,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Monospace,
                    )
                    IconButton(
                        onClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText(state.userCode, state.userCode))
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.settings_codex_copy),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.settings_codex_polling),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DialogError(state.error, state.errorText)
                if (state.error != null || state.errorText != null) {
                    TextButton(onClick = actions.startCodex) {
                        Text(stringResource(R.string.settings_try_again))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = actions.dismissSignIn) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}

@Composable
private fun ClaudeDialog(
    state: SignInState.Claude,
    busy: Busy?,
    claudeCode: TextFieldState,
    actions: SettingsActions,
) {
    AlertDialog(
        onDismissRequest = actions.dismissSignIn,
        title = { Text(stringResource(R.string.settings_claude_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_claude_deck),
                    style = MaterialTheme.typography.bodyMedium,
                )
                StepHeading(stringResource(R.string.settings_claude_step_open))
                TextButton(onClick = { actions.onOpenUrl(state.signIn.url) }) {
                    Text(stringResource(R.string.settings_claude_open))
                }
                StepHeading(stringResource(R.string.settings_claude_step_code))
                Text(
                    text = stringResource(R.string.settings_claude_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SecretField(
                    state = claudeCode,
                    label = stringResource(R.string.settings_claude_code),
                    modifier = Modifier.testTag("settings-claude-code"),
                    onDone = actions.connectClaude,
                )
                DialogError(state.error, state.errorText)
            }
        },
        confirmButton = {
            SubmitTextButton(
                label = stringResource(R.string.settings_claude_connect),
                busy = busy == Busy.ClaudeExchange,
                onClick = actions.connectClaude,
            )
        },
        dismissButton = {
            TextButton(onClick = actions.dismissSignIn) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}

@Composable
private fun StepHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun DialogError(error: SignInError?, errorText: String?) {
    val text = errorText ?: error?.let {
        stringResource(
            when (it) {
                SignInError.CodexExpired -> R.string.settings_error_codex_expired
                SignInError.CodexCheckFailed -> R.string.settings_error_codex_check_failed
                SignInError.CodexFailed -> R.string.settings_error_codex_failed
                SignInError.ClaudeCodeMissing -> R.string.settings_error_claude_code_missing
                SignInError.ClaudeExpired -> R.string.settings_error_claude_expired
            },
        )
    } ?: return
    Text(
        text = text,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
    )
}

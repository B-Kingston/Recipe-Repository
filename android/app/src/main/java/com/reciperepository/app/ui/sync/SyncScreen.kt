package com.reciperepository.app.ui.sync

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.data.db.LinkStateEntity
import com.reciperepository.app.data.repo.displayTimestamp
import com.reciperepository.app.sync.DeleteScope
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.settings.CardNote
import com.reciperepository.app.ui.settings.ErrorNote
import com.reciperepository.app.ui.settings.RadioGroup
import com.reciperepository.app.ui.settings.RadioRow
import com.reciperepository.app.ui.settings.SettingsCard
import com.reciperepository.app.ui.settings.StatusChip
import com.reciperepository.app.ui.settings.SubmitButton
import com.reciperepository.app.ui.settings.SwitchRow
import java.time.OffsetDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

/** Text typed in Sync's forms; kept in the ViewModel, never in saved state. */
data class SyncFields(
    val serverAddress: TextFieldState,
    val serverUsername: TextFieldState,
    val serverPassword: TextFieldState,
    val cloudEmail: TextFieldState,
    val cloudCode: TextFieldState,
    val cloudPassphrase: TextFieldState,
    val newPassphrase: TextFieldState,
    val passphraseInput: TextFieldState,
    val keyText: TextFieldState = TextFieldState(),
)

class SyncScreenActions(
    val onBack: () -> Unit = {},
    val onSelectMode: (SyncSetupMode) -> Unit = {},
    val onSignInServer: () -> Unit = {},
    val onScanHub: () -> Unit = {},
    val onSendCode: () -> Unit = {},
    val onVerifyCode: () -> Unit = {},
    val onUnlock: () -> Unit = {},
    val onCreateLibrary: () -> Unit = {},
    val onScanKey: () -> Unit = {},
    val onSyncNow: () -> Unit = {},
    val onUnlink: () -> Unit = {},
    val onLoadDevices: () -> Unit = {},
    val onRefreshAccount: () -> Unit = {},
    val onRemoveDevice: (String) -> Unit = {},
    val onOpenPassphrase: () -> Unit = {},
    val onDismissPassphrase: () -> Unit = {},
    val onSavePassphrase: () -> Unit = {},
    val onDelete: (DeleteScope) -> Unit = {},
    val onMessageShown: () -> Unit = {},
    val onQrScanned: (String) -> Unit = {},
    val onDismissQr: () -> Unit = {},
    val onShowKey: () -> Unit = {},
    val onDismissKeyQr: () -> Unit = {},
    val onKeyCopied: () -> Unit = {},
    val onUsePastedKey: () -> Unit = {},
    val onServerCodeChange: (String) -> Unit = {},
    val onServerUseHttpsChange: (Boolean) -> Unit = {},
    val onToggleServerPassword: () -> Unit = {},
    val onLinkWithCode: () -> Unit = {},
)

@Composable
fun SyncRoute(onBack: () -> Unit) {
    val viewModel = appViewModel<SyncViewModel> { container, _ ->
        SyncViewModel(
            engine = container.syncEngine,
            http = container.http,
            secrets = container.secrets,
            cloudHubUrl = container.cloudHubUrl,
            deviceName = Build.MODEL.takeIf { it.isNotBlank() } ?: "Android",
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.onOpened() }
    val fields = remember(viewModel) {
        SyncFields(
            serverAddress = viewModel.serverAddress,
            serverUsername = viewModel.serverUsername,
            serverPassword = viewModel.serverPassword,
            cloudEmail = viewModel.cloudEmail,
            cloudCode = viewModel.cloudCode,
            cloudPassphrase = viewModel.cloudPassphrase,
            newPassphrase = viewModel.newPassphrase,
            passphraseInput = viewModel.passphraseInput,
            keyText = viewModel.keyText,
        )
    }
    val actions = remember(viewModel, onBack) {
        SyncScreenActions(
            onBack = onBack,
            onSelectMode = viewModel::selectMode,
            onSignInServer = viewModel::signInServer,
            onScanHub = { viewModel.openQr(QrTarget.Hub) },
            onSendCode = viewModel::sendCode,
            onVerifyCode = viewModel::verifyCode,
            onUnlock = viewModel::unlockWithPassphrase,
            onCreateLibrary = viewModel::createCloudLibrary,
            onScanKey = { viewModel.openQr(QrTarget.Key) },
            onSyncNow = viewModel::syncNow,
            onUnlink = viewModel::unlink,
            onLoadDevices = viewModel::loadDevices,
            onRefreshAccount = viewModel::refreshAccount,
            onRemoveDevice = viewModel::removeDevice,
            onOpenPassphrase = viewModel::openPassphraseDialog,
            onDismissPassphrase = viewModel::dismissPassphraseDialog,
            onSavePassphrase = viewModel::savePassphrase,
            onDelete = viewModel::delete,
            onMessageShown = viewModel::messageShown,
            onQrScanned = viewModel::onQrScanned,
            onDismissQr = viewModel::dismissQr,
            onShowKey = viewModel::openKeyQr,
            onDismissKeyQr = viewModel::dismissKeyQr,
            onKeyCopied = viewModel::keyCopied,
            onUsePastedKey = viewModel::usePastedKey,
            onServerCodeChange = viewModel::updateServerCode,
            onServerUseHttpsChange = viewModel::setServerUseHttps,
            onToggleServerPassword = viewModel::toggleServerPassword,
            onLinkWithCode = viewModel::linkWithCode,
        )
    }
    SyncScreen(state, fields, actions)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(
    state: SyncUiState,
    fields: SyncFields,
    actions: SyncScreenActions,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbars = remember { SnackbarHostState() }
    val message by rememberUpdatedState(state.message)
    LaunchedEffect(Unit) {
        snapshotFlow { message }
            .filterNotNull()
            .collectLatest { shown ->
                actions.onMessageShown()
                snackbars.showSnackbar(shown)
            }
    }
    var showDelete by remember { mutableStateOf(false) }
    LaunchedEffect(state.link?.hub) {
        if (state.link == null) showDelete = false
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = stringResource(R.string.sync_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.sync_back),
                        )
                    }
                },
            )
        },
        snackbarHost = {
            SnackbarHost(snackbars) { data ->
                Snackbar(data, modifier = Modifier.testTag("sync-snackbar"))
            }
        },
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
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
                when {
                    state.loading -> LoadingState()
                    state.link == null -> UnlinkedContent(state, fields, actions)
                    else -> LinkedContent(state, state.link, actions, onOpenDelete = {
                        actions.onRefreshAccount()
                        showDelete = true
                    })
                }
            }
        }
    }
    if (state.qrTarget != null) {
        QrScannerDialog(onScanned = actions.onQrScanned, onDismiss = actions.onDismissQr)
    }
    if (state.passphraseDialog) {
        PassphraseDialog(fields.passphraseInput, state.busy, actions.onDismissPassphrase, actions.onSavePassphrase)
    }
    if (state.keyDialog && state.keyQr != null) {
        ShowKeyDialog(
            payload = state.keyQr,
            onCopy = actions.onKeyCopied,
            onDismiss = actions.onDismissKeyQr,
        )
    }
    val link = state.link
    if (showDelete && link != null && link.hub == "cloud") {
        val devices = link.devices
        val hasPassphrase = link.hasPassphrase
        val guard = devices == null || hasPassphrase == null || (devices <= 1 && !hasPassphrase)
        DeleteControlSheet(
            guard = guard,
            busy = state.busy,
            onConfirm = { scope ->
                showDelete = false
                actions.onDelete(scope)
            },
            onOpenPassphrase = {
                showDelete = false
                actions.onOpenPassphrase()
            },
            onDismiss = { showDelete = false },
        )
    }
}

@Composable
private fun UnlinkedContent(state: SyncUiState, fields: SyncFields, actions: SyncScreenActions) {
    SettingsCard(title = stringResource(R.string.sync_mode_label)) {
        RadioGroup {
            RadioRow(
                label = stringResource(R.string.sync_mode_off),
                selected = state.mode == SyncSetupMode.Off,
                onSelect = { actions.onSelectMode(SyncSetupMode.Off) },
                modifier = Modifier.testTag("sync-mode-off"),
            )
            RadioRow(
                label = stringResource(R.string.sync_mode_server),
                selected = state.mode == SyncSetupMode.Server,
                onSelect = { actions.onSelectMode(SyncSetupMode.Server) },
                modifier = Modifier.testTag("sync-mode-server"),
            )
            if (state.cloudAvailable) {
                RadioRow(
                    label = stringResource(R.string.sync_mode_cloud),
                    selected = state.mode == SyncSetupMode.Cloud,
                    onSelect = { actions.onSelectMode(SyncSetupMode.Cloud) },
                    modifier = Modifier.testTag("sync-mode-cloud"),
                )
            }
        }
        if (state.mode == SyncSetupMode.Off) {
            CardNote(stringResource(R.string.sync_off_note))
        }
    }
    when (state.mode) {
        SyncSetupMode.Off -> {}
        SyncSetupMode.Server -> ServerSetupCard(state, fields, actions)
        SyncSetupMode.Cloud -> if (state.cloudAvailable) CloudSetupCard(state, fields, actions)
    }
}

@Composable
private fun ServerSetupCard(state: SyncUiState, fields: SyncFields, actions: SyncScreenActions) {
    val rawAddress = fields.serverAddress.text.toString().trim()
    val normalised = normaliseServerUrl(rawAddress, state.serverUseHttps)
    val unencrypted = rawAddress.isNotEmpty() && normalised?.startsWith("http://") == true
    SettingsCard(title = stringResource(R.string.sync_mode_server)) {
        CardNote(stringResource(R.string.sync_server_note))
        OutlinedTextField(
            state = fields.serverAddress,
            label = { Text(stringResource(R.string.sync_server_address)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("sync-server-address"),
        )
        SwitchRow(
            label = stringResource(R.string.sync_server_use_https),
            checked = state.serverUseHttps,
            onCheckedChange = actions.onServerUseHttpsChange,
            modifier = Modifier.testTag("sync-server-use-https"),
        )
        if (unencrypted) {
            ErrorNote(stringResource(R.string.sync_unencrypted))
        }
        OutlinedTextField(
            value = state.serverCode,
            onValueChange = actions.onServerCodeChange,
            label = { Text(stringResource(R.string.sync_server_code)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().testTag("sync-server-code"),
        )
        SubmitButton(
            label = stringResource(R.string.sync_server_link),
            busy = state.busy,
            onClick = actions.onLinkWithCode,
            modifier = Modifier.testTag("sync-server-link"),
        )
        OutlinedButton(
            onClick = actions.onScanHub,
            modifier = Modifier.testTag("sync-scan-hub"),
        ) {
            Text(stringResource(R.string.sync_server_scan_qr_instead))
        }
        TextButton(
            onClick = actions.onToggleServerPassword,
            modifier = Modifier.testTag("sync-server-password-toggle"),
        ) {
            Text(
                stringResource(
                    if (state.serverPasswordMode) {
                        R.string.sync_server_code_toggle
                    } else {
                        R.string.sync_server_password_toggle
                    },
                ),
            )
        }
        if (state.serverPasswordMode) {
            OutlinedTextField(
                state = fields.serverUsername,
                label = { Text(stringResource(R.string.sync_server_username)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth().testTag("sync-server-username"),
            )
            OutlinedSecureTextField(
                state = fields.serverPassword,
                label = { Text(stringResource(R.string.sync_server_password)) },
                modifier = Modifier.fillMaxWidth().testTag("sync-server-password"),
            )
            SubmitButton(
                label = stringResource(R.string.sync_server_sign_in),
                busy = state.busy,
                onClick = actions.onSignInServer,
                modifier = Modifier.testTag("sync-server-sign-in"),
            )
        }
    }
}

@Composable
private fun CloudSetupCard(state: SyncUiState, fields: SyncFields, actions: SyncScreenActions) {
    SettingsCard(title = stringResource(R.string.sync_mode_cloud)) {
        when (state.cloudStep) {
            CloudStep.Email -> {
                CardNote(stringResource(R.string.sync_cloud_email_note))
                OutlinedTextField(
                    state = fields.cloudEmail,
                    label = { Text(stringResource(R.string.sync_cloud_email)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth().testTag("sync-cloud-email"),
                )
                SubmitButton(
                    label = stringResource(R.string.sync_cloud_send_code),
                    busy = state.busy,
                    onClick = actions.onSendCode,
                    modifier = Modifier.testTag("sync-cloud-send-code"),
                )
            }
            CloudStep.Code -> {
                CardNote(stringResource(R.string.sync_cloud_code_note))
                OutlinedTextField(
                    state = fields.cloudCode,
                    label = { Text(stringResource(R.string.sync_cloud_code)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("sync-cloud-code"),
                )
                SubmitButton(
                    label = stringResource(R.string.sync_cloud_verify),
                    busy = state.busy,
                    onClick = actions.onVerifyCode,
                    modifier = Modifier.testTag("sync-cloud-verify"),
                )
            }
            CloudStep.Passphrase -> {
                CardNote(stringResource(R.string.sync_cloud_unlock_note))
                OutlinedSecureTextField(
                    state = fields.cloudPassphrase,
                    label = { Text(stringResource(R.string.sync_cloud_passphrase)) },
                    modifier = Modifier.fillMaxWidth().testTag("sync-cloud-passphrase"),
                )
                SubmitButton(
                    label = stringResource(R.string.sync_cloud_unlock),
                    busy = state.busy,
                    onClick = actions.onUnlock,
                    modifier = Modifier.testTag("sync-cloud-unlock"),
                )
                OutlinedButton(
                    onClick = actions.onScanKey,
                    modifier = Modifier.testTag("sync-cloud-scan-key"),
                ) {
                    Text(stringResource(R.string.sync_cloud_scan_key))
                }
                PasteKeyField(fields, actions)
            }
            CloudStep.NewLibrary -> {
                CardNote(stringResource(R.string.sync_cloud_new_note))
                Text(
                    text = stringResource(R.string.sync_cloud_new_library),
                    style = MaterialTheme.typography.titleMedium,
                )
                OutlinedSecureTextField(
                    state = fields.newPassphrase,
                    label = { Text(stringResource(R.string.sync_cloud_passphrase_optional)) },
                    modifier = Modifier.fillMaxWidth().testTag("sync-cloud-new-passphrase"),
                )
                CardNote(stringResource(R.string.sync_cloud_passphrase_warning))
                SubmitButton(
                    label = stringResource(R.string.sync_cloud_create_library),
                    busy = state.busy,
                    onClick = actions.onCreateLibrary,
                    modifier = Modifier.testTag("sync-cloud-create-library"),
                )
                OutlinedButton(
                    onClick = actions.onScanKey,
                    modifier = Modifier.testTag("sync-cloud-scan-key"),
                ) {
                    Text(stringResource(R.string.sync_cloud_scan_key))
                }
                PasteKeyField(fields, actions)
            }
        }
    }
}

@Composable
private fun PasteKeyField(fields: SyncFields, actions: SyncScreenActions) {
    OutlinedTextField(
        state = fields.keyText,
        label = { Text(stringResource(R.string.sync_key_paste)) },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        modifier = Modifier.fillMaxWidth().testTag("sync-cloud-key-text"),
    )
    OutlinedButton(
        onClick = actions.onUsePastedKey,
        modifier = Modifier.testTag("sync-cloud-use-key"),
    ) {
        Text(stringResource(R.string.sync_key_use))
    }
}

@Composable
private fun LinkedContent(
    state: SyncUiState,
    link: LinkStateEntity,
    actions: SyncScreenActions,
    onOpenDelete: () -> Unit,
) {
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMillis = System.currentTimeMillis()
        }
    }
    val cloud = link.hub == "cloud"
    val status = statusLine(link, nowMillis)
    SettingsCard(
        title = stringResource(if (cloud) R.string.sync_linked_cloud else R.string.sync_linked_server),
        status = {
            StatusChip(
                text = status,
                connected = link.lastError == null && link.conflictCount == 0,
            )
        },
    ) {
        Text(
            text = link.hubUrl,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (link.hubUrl.startsWith("http://")) {
            ErrorNote(stringResource(R.string.sync_unencrypted))
        }
        if (cloud && state.signedInAs != null) {
            CardNote(stringResource(R.string.sync_signed_in_as, state.signedInAs))
        }
        Text(text = status, style = MaterialTheme.typography.titleMedium)
        if (link.lastError != null && link.lastError != status) {
            ErrorNote(link.lastError)
        }
        if (link.notice != null) {
            CardNote(stringResource(R.string.sync_notice_label) + ": " + link.notice)
        }
        SubmitButton(
            label = stringResource(R.string.sync_sync_now),
            busy = state.busy,
            onClick = actions.onSyncNow,
            modifier = Modifier.testTag("sync-now"),
        )
        OutlinedButton(
            onClick = actions.onUnlink,
            enabled = !state.busy,
            modifier = Modifier.testTag("sync-unlink"),
        ) {
            Text(stringResource(R.string.sync_unlink))
        }
        if (cloud) {
            val label = if (link.hasPassphrase == true) {
                stringResource(R.string.sync_passphrase_change)
            } else {
                stringResource(R.string.sync_passphrase_set)
            }
            OutlinedButton(
                onClick = actions.onOpenPassphrase,
                enabled = !state.busy,
                modifier = Modifier.testTag("sync-passphrase"),
            ) {
                Text(label)
            }
            OutlinedButton(
                onClick = actions.onShowKey,
                enabled = !state.busy,
                modifier = Modifier.testTag("sync-show-key"),
            ) {
                Text(stringResource(R.string.sync_show_key))
            }
        }
    }
    DevicesCard(state, actions)
    if (cloud) {
        OutlinedButton(
            onClick = onOpenDelete,
            enabled = !state.busy,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth().testTag("sync-delete"),
        ) {
            Text(stringResource(R.string.sync_delete))
        }
    }
}

@Composable
private fun DevicesCard(state: SyncUiState, actions: SyncScreenActions) {
    SettingsCard(title = stringResource(R.string.sync_devices_title)) {
        when {
            state.devicesLoading && state.devices.isEmpty() -> CardNote(stringResource(R.string.sync_devices_loading))
            state.devicesError -> {
                ErrorNote(stringResource(R.string.sync_devices_failed))
                TextButton(onClick = actions.onLoadDevices) {
                    Text(stringResource(R.string.sync_devices_retry))
                }
            }
            state.devices.isEmpty() -> CardNote(stringResource(R.string.sync_devices_empty))
            else -> state.devices.forEach { device ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = device.name.ifBlank { device.id },
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        val seen = device.lastSeenAt.takeIf { it.isNotBlank() }?.let(::displayTimestamp)
                        val details = listOfNotNull(
                            seen,
                            if (device.current) stringResource(R.string.sync_device_current) else null,
                        ).joinToString(" · ")
                        if (details.isNotEmpty()) {
                            Text(
                                text = details,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (!device.current) {
                        TextButton(onClick = { actions.onRemoveDevice(device.id) }) {
                            Text(stringResource(R.string.sync_device_remove))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShowKeyDialog(
    payload: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_key_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CardNote(stringResource(R.string.sync_key_warning))
                KeyQrCode(
                    payload = payload,
                    description = stringResource(R.string.sync_key_description),
                    modifier = Modifier.size(240.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Library key", payload))
                    onCopy()
                },
                modifier = Modifier.testTag("sync-key-copy"),
            ) {
                Text(stringResource(R.string.sync_key_copy))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.sync_qr_close))
            }
        },
    )
}

@Composable
private fun PassphraseDialog(
    input: TextFieldState,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_passphrase_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CardNote(stringResource(R.string.sync_passphrase_note))
                OutlinedSecureTextField(
                    state = input,
                    label = { Text(stringResource(R.string.sync_cloud_passphrase)) },
                    modifier = Modifier.fillMaxWidth().testTag("sync-passphrase-input"),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = !busy) {
                Text(stringResource(R.string.sync_passphrase_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.sync_delete_cancel))
            }
        },
    )
}

@Composable
private fun statusLine(link: LinkStateEntity, nowMillis: Long): String {
    if (link.lastError == "Offline") return stringResource(R.string.sync_status_offline)
    if (link.conflictCount > 0) {
        return if (link.conflictCount == 1) {
            stringResource(R.string.sync_status_conflict_one)
        } else {
            stringResource(R.string.sync_status_conflicts, link.conflictCount)
        }
    }
    link.lastError?.let { return it }
    val last = link.lastSyncedAt ?: return stringResource(R.string.sync_status_not_synced)
    val instant = runCatching { OffsetDateTime.parse(last).toInstant().toEpochMilli() }.getOrNull() ?: return last
    val minutes = ((nowMillis - instant).coerceAtLeast(0) / 60_000L)
    return when {
        minutes < 1 -> stringResource(R.string.sync_status_synced_just_now)
        minutes < 60 -> stringResource(R.string.sync_status_synced_minutes, minutes.toInt())
        minutes < 24 * 60 -> stringResource(R.string.sync_status_synced_hours, (minutes / 60).toInt())
        else -> stringResource(R.string.sync_status_synced_days, (minutes / (24 * 60)).toInt())
    }
}

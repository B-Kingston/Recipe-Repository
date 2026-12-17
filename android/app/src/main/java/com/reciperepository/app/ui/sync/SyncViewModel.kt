package com.reciperepository.app.ui.sync

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.data.db.LinkStateEntity
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.sync.DeleteResult
import com.reciperepository.app.sync.DeleteScope
import com.reciperepository.app.sync.DeviceInfo
import com.reciperepository.app.sync.HubKind
import com.reciperepository.app.sync.SyncClient
import com.reciperepository.app.sync.SyncCrypto
import com.reciperepository.app.sync.SyncEngine
import com.reciperepository.app.sync.SyncException
import com.reciperepository.app.sync.SyncRunResult
import com.reciperepository.app.sync.WrappedKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

enum class SyncSetupMode { Off, Server, Cloud }

enum class CloudStep { Email, Code, Passphrase, NewLibrary }

enum class QrTarget { Hub, Key }

data class SyncUiState(
    val loading: Boolean = true,
    val link: LinkStateEntity? = null,
    val mode: SyncSetupMode = SyncSetupMode.Off,
    val cloudStep: CloudStep = CloudStep.Email,
    val qrTarget: QrTarget? = null,
    val devices: List<DeviceInfo> = emptyList(),
    val devicesLoading: Boolean = false,
    val devicesError: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val signedInAs: String? = null,
    val passphraseDialog: Boolean = false,
    val cloudAvailable: Boolean = false,
    val keyQr: String? = null,
    val keyDialog: Boolean = false,
    val serverCode: String = "",
    val serverUseHttps: Boolean = true,
    val serverPasswordMode: Boolean = false,
)

/**
 * The sync settings screen: linking (server or cloud, with passphrase or key
 * QR), status, devices, passphrase, unlink, and the cloud Delete control.
 */
class SyncViewModel(
    private val engine: SyncEngine,
    private val http: OkHttpClient,
    private val secrets: SecretStore,
    private val cloudHubUrl: String,
    private val deviceName: String,
) : ViewModel() {

    private val cloudBaseUrl = cloudHubUrl.trim().trimEnd('/')
    private val cloudAvailable = cloudBaseUrl.isNotEmpty()
    private val _state = MutableStateFlow(SyncUiState(cloudAvailable = cloudAvailable))
    val state: StateFlow<SyncUiState> = _state.asStateFlow()

    val serverAddress = TextFieldState()
    val serverUsername = TextFieldState()
    val serverPassword = TextFieldState()
    val cloudEmail = TextFieldState()
    val cloudCode = TextFieldState()
    val cloudPassphrase = TextFieldState()
    val keyText = TextFieldState()
    val newPassphrase = TextFieldState()
    val passphraseInput = TextFieldState()

    private var pendingCloudToken: String? = null
    private var pendingCloudWrapped: WrappedKey? = null
    private var pendingCloudEmail: String? = null

    init {
        viewModelScope.launch {
            var hadLink = false
            engine.observeLinkState().collect { link ->
                val wasLinked = hadLink
                hadLink = link != null
                _state.update { current ->
                    current.copy(
                        loading = false,
                        link = link,
                        signedInAs = when {
                            link?.hub != "cloud" -> null
                            pendingCloudEmail != null -> pendingCloudEmail
                            else -> secrets.get(SyncEngine.EMAIL_SECRET)
                        },
                    )
                }
                if (wasLinked && link == null) showNoticeIfAny()
            }
        }
    }

    fun onOpened() {
        viewModelScope.launch {
            showNoticeIfAny()
            engine.refreshAccount()
            loadDevicesInternal()
        }
    }

    private suspend fun showNoticeIfAny() {
        engine.takeNotice()?.let { message ->
            _state.update { it.copy(message = message) }
        }
    }

    fun messageShown() {
        _state.update { if (it.message == null) it else it.copy(message = null) }
    }

    fun selectMode(mode: SyncSetupMode) {
        if (mode == SyncSetupMode.Cloud && !cloudAvailable) return
        _state.update {
            it.copy(mode = mode, cloudStep = CloudStep.Email, message = null)
        }
    }

    fun openQr(target: QrTarget) {
        _state.update { it.copy(qrTarget = target) }
    }

    fun dismissQr() {
        _state.update { it.copy(qrTarget = null) }
    }

    fun refreshAccount() {
        viewModelScope.launch {
            engine.refreshAccount()
            loadDevicesInternal()
        }
    }

    fun loadDevices() {
        viewModelScope.launch { loadDevicesInternal() }
    }

    private suspend fun loadDevicesInternal() {
        if (engine.linkState() == null) {
            _state.update { it.copy(devices = emptyList(), devicesLoading = false, devicesError = false) }
            return
        }
        _state.update { it.copy(devicesLoading = true, devicesError = false) }
        val devices = engine.devices()
        _state.update {
            it.copy(
                devices = devices.orEmpty(),
                devicesLoading = false,
                devicesError = devices == null,
            )
        }
    }

    fun updateServerCode(value: String) {
        _state.update { it.copy(serverCode = value.filter { it.isDigit() }.take(4)) }
    }

    fun setServerUseHttps(enabled: Boolean) {
        _state.update { it.copy(serverUseHttps = enabled) }
    }

    fun toggleServerPassword() {
        _state.update { it.copy(serverPasswordMode = !it.serverPasswordMode) }
    }

    private fun normalisedServerAddress(): String? =
        normaliseServerUrl(serverAddress.text.toString(), _state.value.serverUseHttps)

    fun linkWithCode() {
        if (_state.value.busy) return
        val baseUrl = normalisedServerAddress()
        if (baseUrl == null) {
            _state.update { it.copy(message = "Enter the server address, like minibuntu:3000.") }
            return
        }
        val code = _state.value.serverCode
        if (code.length != 4) {
            _state.update { it.copy(message = "Enter the 4-digit pairing code.") }
            return
        }
        busy(errorMapper = ::linkMessage) {
            val client = SyncClient(http, baseUrl, HubKind.Server)
            val token = client.pair(code, deviceName)
            engine.link(HubKind.Server, baseUrl, token, null)
            _state.update { it.copy(serverCode = "") }
            afterLinked("Linked to My server.")
        }
    }

    fun signInServer() {
        if (_state.value.busy) return
        val baseUrl = normalisedServerAddress()
        if (baseUrl == null) {
            _state.update { it.copy(message = "Enter the server address, like minibuntu:3000.") }
            return
        }
        val username = serverUsername.text.toString().trim()
        val password = serverPassword.text.toString()
        if (username.isEmpty() || password.isEmpty()) {
            _state.update { it.copy(message = "Enter your username and password.") }
            return
        }
        busy(errorMapper = ::linkMessage) {
            val client = SyncClient(http, baseUrl, HubKind.Server)
            val token = client.login(username, password, deviceName)
            engine.link(HubKind.Server, baseUrl, token, null)
            serverPassword.clearText()
            afterLinked("Linked to My server.")
        }
    }

    fun onQrScanned(raw: String) {
        val target = _state.value.qrTarget
        _state.update { it.copy(qrTarget = null) }
        if (target == null) return
        when (target) {
            QrTarget.Hub -> linkFromHubQr(raw)
            QrTarget.Key -> linkFromKeyQr(raw)
        }
    }

    private fun linkFromHubQr(raw: String) {
        val parsed = SyncCrypto.parseHubQr(raw)
        if (parsed == null) {
            _state.update { it.copy(message = "That QR code isn't a server pairing code.") }
            return
        }
        val (baseUrl, code) = parsed
        busy(errorMapper = ::linkMessage) {
            val url = normaliseServerUrl(baseUrl, useHttps = true) ?: baseUrl
            val client = SyncClient(http, url, HubKind.Server)
            val token = client.pair(code, deviceName)
            engine.link(HubKind.Server, url, token, null)
            afterLinked("Linked to My server.")
        }
    }

    fun usePastedKey() {
        if (_state.value.busy) return
        val token = pendingCloudToken
        if (token == null) {
            _state.update { it.copy(message = "Verify your email first.") }
            return
        }
        val raw = keyText.text.toString().trim()
        val key = SyncCrypto.parseKeyQr(raw)
        if (key == null) {
            _state.update { it.copy(message = "That isn't a library key.") }
            return
        }
        val email = pendingCloudEmail
        keyText.clearText()
        busy {
            linkCloud(token, key, email, "Cloud sync is on.")
        }
    }

    fun openKeyQr() {
        viewModelScope.launch {
            val payload = engine.keyQrPayload()
            if (payload == null) {
                _state.update { it.copy(message = "The cloud library key is missing.") }
            } else {
                _state.update { it.copy(keyQr = payload, keyDialog = true) }
            }
        }
    }

    fun dismissKeyQr() {
        _state.update { it.copy(keyQr = null, keyDialog = false) }
    }

    fun keyCopied() {
        _state.update { it.copy(message = "Library key copied.") }
    }

    private fun linkFromKeyQr(raw: String) {
        val token = pendingCloudToken
        if (token == null) {
            _state.update { it.copy(message = "Verify your email first.") }
            return
        }
        val key = SyncCrypto.parseKeyQr(raw)
        if (key == null) {
            _state.update { it.copy(message = "That QR code isn't a library key.") }
            return
        }
        val email = pendingCloudEmail
        busy {
            linkCloud(token, key, email, "Cloud sync is on.")
        }
    }

    fun sendCode() {
        if (_state.value.busy) return
        val email = cloudEmail.text.toString().trim()
        if (email.isEmpty()) {
            _state.update { it.copy(message = "Enter your email address.") }
            return
        }
        busy {
            SyncClient(http, cloudBaseUrl, HubKind.Cloud).authStart(email)
            pendingCloudEmail = email
            _state.update { it.copy(cloudStep = CloudStep.Code, message = "Check your email for the code.") }
        }
    }

    fun verifyCode() {
        if (_state.value.busy) return
        val email = pendingCloudEmail ?: cloudEmail.text.toString().trim()
        val code = cloudCode.text.toString().trim()
        if (email.isEmpty()) {
            _state.update { it.copy(message = "Enter your email address.", cloudStep = CloudStep.Email) }
            return
        }
        if (code.isEmpty()) {
            _state.update { it.copy(message = "Enter the code from your email.") }
            return
        }
        busy {
            val client = SyncClient(http, cloudBaseUrl, HubKind.Cloud)
            val verified = client.authVerify(email, code, deviceName)
            pendingCloudToken = verified.token
            pendingCloudEmail = email
            val authed = SyncClient(http, cloudBaseUrl, HubKind.Cloud, verified.token)
            val wrapped = authed.getKey()
            pendingCloudWrapped = wrapped
            cloudCode.clearText()
            cloudPassphrase.clearText()
            newPassphrase.clearText()
            _state.update {
                it.copy(
                    cloudStep = if (wrapped == null) CloudStep.NewLibrary else CloudStep.Passphrase,
                    message = null,
                )
            }
        }
    }

    fun unlockWithPassphrase() {
        if (_state.value.busy) return
        val token = pendingCloudToken
        val wrapped = pendingCloudWrapped
        val passphrase = cloudPassphrase.text.toString()
        if (token == null || wrapped == null) {
            _state.update { it.copy(cloudStep = CloudStep.Email, message = "Verify your email first.") }
            return
        }
        if (passphrase.isEmpty()) {
            _state.update { it.copy(message = "Enter a sync passphrase.") }
            return
        }
        busy {
            val key = try {
                withContext(Dispatchers.Default) { SyncCrypto.unwrapKey(wrapped, passphrase) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(message = "That passphrase didn't unlock your library.") }
                return@busy
            }
            cloudPassphrase.clearText()
            linkCloud(token, key, pendingCloudEmail, "Cloud sync is on.")
        }
    }

    fun createCloudLibrary() {
        if (_state.value.busy) return
        val token = pendingCloudToken
        if (token == null) {
            _state.update { it.copy(cloudStep = CloudStep.Email, message = "Verify your email first.") }
            return
        }
        val passphrase = newPassphrase.text.toString()
        busy {
            val key = SyncCrypto.newLibraryKey()
            if (passphrase.isNotEmpty()) {
                val wrapped = withContext(Dispatchers.Default) { SyncCrypto.wrapKey(key, passphrase) }
                val authed = SyncClient(http, cloudBaseUrl, HubKind.Cloud, token, key)
                authed.putKey(wrapped)
            }
            newPassphrase.clearText()
            linkCloud(token, key, pendingCloudEmail, "Cloud sync is on.")
        }
    }

    private suspend fun linkCloud(token: String, key: ByteArray, email: String?, success: String) {
        engine.link(HubKind.Cloud, cloudBaseUrl, token, key)
        email?.let { secrets.put(SyncEngine.EMAIL_SECRET, it) }
        pendingCloudToken = null
        pendingCloudWrapped = null
        pendingCloudEmail = null
        val savedEmail = email
        afterLinked(success, signedInAs = savedEmail)
    }

    private suspend fun afterLinked(success: String, signedInAs: String? = null) {
        engine.refreshAccount()
        loadDevicesInternal()
        val result = engine.syncNow()
        val message = when (result) {
            is SyncRunResult.Success -> if (result.rejected > 0) "Some changes couldn't be read and were left out." else success
            is SyncRunResult.Failed -> result.message
            is SyncRunResult.Unlinked -> result.message
            SyncRunResult.NotLinked -> success
        }
        _state.update {
            it.copy(
                mode = SyncSetupMode.Off,
                message = message,
                signedInAs = signedInAs ?: it.signedInAs,
            )
        }
    }

    fun syncNow() {
        if (_state.value.busy) return
        busy {
            val result = engine.syncNow()
            val message = when (result) {
                is SyncRunResult.Success ->
                    if (result.rejected > 0) "Some changes couldn't be read and were left out." else "Synced."
                is SyncRunResult.Failed -> result.message
                is SyncRunResult.Unlinked -> result.message
                SyncRunResult.NotLinked -> "Sync is off."
            }
            engine.refreshAccount()
            loadDevicesInternal()
            _state.update { it.copy(message = message) }
        }
    }

    fun unlink() {
        if (_state.value.busy) return
        busy {
            val message = engine.unlinkKeepLocal()
            _state.update {
                it.copy(
                    message = message,
                    devices = emptyList(),
                    devicesError = false,
                    signedInAs = null,
                    qrTarget = null,
                    passphraseDialog = false,
                )
            }
        }
    }

    fun removeDevice(id: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            if (engine.removeDevice(id)) {
                loadDevicesInternal()
            } else {
                _state.update { it.copy(message = "That device couldn't be removed.") }
            }
        }
    }

    fun openPassphraseDialog() {
        passphraseInput.clearText()
        _state.update { it.copy(passphraseDialog = true) }
    }

    fun dismissPassphraseDialog() {
        passphraseInput.clearText()
        _state.update { it.copy(passphraseDialog = false) }
    }

    fun savePassphrase() {
        val passphrase = passphraseInput.text.toString()
        if (passphrase.isEmpty()) {
            _state.update { it.copy(message = "Enter a sync passphrase.") }
            return
        }
        dismissPassphraseDialog()
        busy {
            try {
                engine.setPassphrase(passphrase)
                engine.refreshAccount()
                _state.update { it.copy(message = "Sync passphrase saved.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = syncMessage(e)) }
            }
        }
    }

    fun delete(scope: DeleteScope) {
        if (_state.value.busy) return
        busy {
            val result = engine.delete(scope)
            when (result) {
                is DeleteResult.Done -> _state.update {
                    it.copy(
                        message = result.message,
                        devices = emptyList(),
                        signedInAs = null,
                    )
                }
                is DeleteResult.Failed -> _state.update { it.copy(message = result.message) }
            }
        }
    }

    private fun busy(errorMapper: (Throwable) -> String = ::syncMessage, block: suspend () -> Unit) {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = errorMapper(e)) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun syncMessage(error: Throwable): String = when (error) {
        is SyncException.Http -> error.message
        is SyncException.Network -> "Offline"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "Sync failed. Try again."
    }

    private fun linkMessage(error: Throwable): String = when (error) {
        is SyncException.Http -> when {
            error.status == 401 && error.code == "bad_code" ->
                "That code is wrong or has expired. Make a new one in Settings → Devices on the server."
            error.status == 429 || error.code == "rate_limited" ->
                "Too many tries. Wait a few minutes."
            else -> error.message
        }
        is SyncException.Network -> "Offline"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "Sync failed. Try again."
    }
}

/**
 * Normalises what the cook typed for the server: an explicit http:// or
 * https:// wins, else a bare hostname uses the HTTPS switch (default on).
 */
internal fun normaliseServerUrl(raw: String, useHttps: Boolean): String? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    val scheme = when {
        value.startsWith("https://", ignoreCase = true) -> "https"
        value.startsWith("http://", ignoreCase = true) -> "http"
        value.contains("://") -> return null
        else -> if (useHttps) "https" else "http"
    }
    val withoutScheme = when {
        value.startsWith("https://", ignoreCase = true) -> value.substring(8)
        value.startsWith("http://", ignoreCase = true) -> value.substring(7)
        else -> value
    }
    val parsed = "$scheme://$withoutScheme".toHttpUrlOrNull() ?: return null
    if (parsed.host.isBlank()) return null
    return parsed.toString().trimEnd('/')
}
